package com.company.hrms.astra.core;

import com.company.hrms.astra.ledger.DecisionSnapshot;
import com.company.hrms.astra.ledger.EventStore;
import com.company.hrms.astra.ledger.LedgerSnapshot;
import com.company.hrms.astra.ledger.OpStateVerifier;
import com.company.hrms.astra.protocol.Actor;
import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.protocol.ErrorCode;
import com.company.hrms.astra.protocol.Aes256Gcm;
import com.company.hrms.astra.protocol.OpState;
import com.company.hrms.astra.spi.SpiChecks;
import com.company.hrms.astra.spi.hrms.HrmsGateway;
import com.company.hrms.astra.spi.loop.LoopContext;
import com.company.hrms.astra.spi.loop.StepOutcome;
import com.company.hrms.astra.spi.model.ModelAdapter;
import com.company.hrms.astra.spi.model.ModelProviderCatalog;
import com.company.hrms.astra.spi.scope.DataScope;

import com.fasterxml.jackson.databind.JsonNode;

import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/** 会话的账本驱动运行时。一个驱动拥有推进权，消息、取消及审批可经账本并发提交。 */
public final class SessionRuntime implements LoopContext {
    public static final String INVALID_MODEL_PROVIDER = "invalidModelProvider";

    private final SessionJournal journal;
    private final RevisionPinResolver revisions;
    private final InboxManager inbox;
    private final ModelProviderCatalog providers;
    private final DecisionService decisions;
    private final ModelStep model;
    private final ToolBatchRunner tools;

    public SessionRuntime(Session settings, Services services) {
        this(settings, services, (seq, chunks) -> chunks.forEach(settings.textDeltas()));
    }

    public SessionRuntime(Session settings, Services services, BiConsumer<Long, List<String>> confirmedText) {
        SpiChecks.require(confirmedText != null, "confirmedText");
        journal = new SessionJournal(services.store(),
                new SessionJournal.Identity(settings.sessionKey(), settings.agentId(), settings.actor()), services.clock());
        revisions = services.revisions();
        inbox = new InboxManager(journal);
        providers = services.providers();
        decisions = new DecisionService(journal, services.approvals(), services.clock());
        var prompts = new PromptComposer(services.clock());
        var effects = new EffectRuntime(journal, services.hrms(), decisions);
        tools = new ToolBatchRunner(journal, new ToolBatchRunner.Ports(revisions, settings.scope(), prompts,
                decisions, effects, new ToolResults(services.cipher())));
        model = new ModelStep(journal, new ModelStep.Ports(revisions, prompts, services.blobs(), services.model(),
                confirmedText));
        var snapshot = journal.load();
        LedgerSnapshot.restore(settings.sessionKey(), snapshot.head(), snapshot.events(), snapshot.state().registers());
    }

    public boolean enqueue(InboxManager.Command command) {
        // 在写入持久化队列前拒绝未知档位，防止无效命令反复阻塞后续回合。
        if (command.modelProvider() != null && (providers == null || providers.find(command.modelProvider()).isEmpty())) {
            throw new AstraException(ErrorCode.E_RELATION, "模型档位不存在或未启用", Map.of(INVALID_MODEL_PROVIDER, true));
        }
        return inbox.enqueue(command);
    }

    public void answer(String decisionId, Actor approver, boolean approve) {
        answer(decisionId, approver, approve, null);
    }

    public void answer(String decisionId, Actor approver, boolean approve, String reason) {
        decisions.answer(decisionId, new DecisionService.Reply(approver, approve, reason, null));
    }

    /** 在账本预演和原子追加边界内校验预期修订与当前作答资格。 */
    public DecisionSnapshot answer(ApprovalAnswer answer) {
        return decisions.answer(answer.decisionId(),
                new DecisionService.Reply(answer.approver(), answer.approve(), answer.reason(), answer.expectedRevision()));
    }

    /** 已绑定可信审批人身份的乐观锁作答请求。 */
    public record ApprovalAnswer(String decisionId, Actor approver, boolean approve, int expectedRevision, String reason) {
        public ApprovalAnswer {
            SpiChecks.text(decisionId, "decisionId");
            SpiChecks.require(approver != null && expectedRevision > 0, "approvalAnswer");
        }
    }

    /** 本人澄清单独提交，批准接口不能代答。payload 为 answers 或 freeText 对象，跳过传 null。 */
    public DecisionSnapshot answerQuestion(String decisionId, Actor actor, int expectedRevision,
                                           JsonNode payload) {
        return decisions.answerQuestion(decisionId, actor, expectedRevision, payload);
    }

    /** 将管理员结论与对应围栏原子写入会话账本。 */
    public DecisionSnapshot reconcile(Reconciliation command) {
        return decisions.reconcile(command);
    }

    /** 使用账本首事件绑定旧会话，对账可在申请人人事档案或 HRMS 暂不可用时完成。 */
    public static DecisionSnapshot reconcileExisting(EventStore store, String sessionKey, Clock clock,
                                                      Reconciliation command) {
        var events = store.load(sessionKey).events();
        if (events.isEmpty()) {
            throw new AstraException(ErrorCode.E_FORBIDDEN, "对账单对应的会话不可用");
        }
        var start = events.get(0).event();
        var identity = new SessionJournal.Identity(sessionKey, start.data().path("agentId").textValue(), start.actor());
        return DecisionService.reconcile(new SessionJournal(store, identity, clock, false), clock, command);
    }

    /** 管理员对未知结果作答时必须提供结论、证据说明和已读修订。 */
    public record Reconciliation(String decisionId, Actor actor, DecisionSnapshot.ReconciliationOutcome outcome,
                                 int expectedRevision, String reason) {
        public Reconciliation {
            SpiChecks.text(decisionId, "decisionId");
            SpiChecks.require(actor != null && outcome != null && expectedRevision > 0, "reconciliation");
            SpiChecks.require(reason != null && !reason.isBlank()
                    && reason.codePointCount(0, reason.length()) <= DecisionService.MAX_ANSWER_REASON, "reason");
        }
    }

    public LedgerSnapshot snapshot() {
        return journal.load();
    }

    public boolean cancel() {
        return journal.update(batch -> {
            var op = ProgramCounter.read(batch.prior());
            op.ifPresent(active -> ProgramCounter.mark(batch, active.phase().kind(), OpState.ControlStatus.CANCEL_REQUESTED));
            return op.isPresent();
        });
    }

    public boolean requestCompaction() {
        return journal.update(batch -> {
            var active = ProgramCounter.read(batch.prior());
            if (active.isEmpty() || active.get().phase().kind() != OpState.PhaseKind.CHECKPOINT
                    || active.get().control().status() == OpState.ControlStatus.CANCEL_REQUESTED) {
                return false;
            }
            TurnLifecycle.openStep(batch, OpState.PhaseKind.COMPACTION);
            return true;
        });
    }

    public static byte[] detailsAad(String sessionKey, long seq) {
        return ToolResults.aad(sessionKey, seq);
    }

    @Override
    public Object schedulingMonitor() {
        return journal.schedulingMonitor();
    }

    @Override
    public String sessionKey() {
        return journal.identity().sessionKey();
    }

    @Override
    public Actor actor() {
        return journal.identity().actor();
    }

    @Override
    public Optional<OpState> opState() {
        var snapshot = journal.load();
        OpStateVerifier.verifyOpCells(snapshot.state());
        return ProgramCounter.read(snapshot);
    }

    @Override
    public boolean claimInput(InputBoundary boundary) {
        if (boundary == InputBoundary.NEXT_STEP) {
            // STEER 只补充当前上下文，不能覆盖回合快照。
            return journal.update(batch -> InboxManager.claim(batch, boundary).isPresent());
        }
        return journal.update(this::startNextTurn);
    }

    private boolean startNextTurn(SessionJournal.Batch batch) {
        // 目录可能在排队期间变更。拒绝和出队同批落账，未获选的输入不能进入模型上下文。
        var pending = InboxManager.next(batch, InputBoundary.NEXT_TURN);
        while (pending.isPresent()) {
            var command = pending.get();
            String requested = command.modelProvider();
            var selected = selectForTurn(requested);
            if (selected == null && (providers != null || requested != null)) {
                InboxManager.reject(batch, command);
                pending = InboxManager.next(batch, InputBoundary.NEXT_TURN);
                continue;
            }
            InboxManager.accept(batch, command);
            revisions.start(journal.identity().agentId(), batch, selected, requested);
            ProgramCounter.mark(batch, OpState.PhaseKind.CHECKPOINT);
            return true;
        }
        return false;
    }

    private ModelProviderCatalog.Provider selectForTurn(String requested) {
        if (providers == null) {
            return null;
        }
        var selected = providers.find(requested);
        if (requested != null && selected.isEmpty()) {
            return providers.find(null).orElse(null);
        }
        return selected.orElse(null);
    }

    @Override
    public ParkedResume resumeParked() {
        return journal.update(batch -> TurnLifecycle.resume(batch, decisions));
    }

    @Override
    public StepOutcome checkpoint() {
        return journal.update(batch -> {
            var revision = revisions.resolve(journal.identity().agentId(), batch.prior());
            if (batch.state().openTurn().lastStep() >= revision.model().maxSteps()) {
                return TurnLifecycle.end(batch, "step-budget");
            }
            TurnLifecycle.openStep(batch, OpState.PhaseKind.MODEL);
            return StepOutcome.RUNNING;
        });
    }

    @Override
    public StepOutcome respond() {
        return model.respond(false);
    }

    @Override
    public StepOutcome drainTools() {
        return tools.advance(false);
    }

    @Override
    public StepOutcome compact() {
        return model.respond(true);
    }

    @Override
    public StepOutcome finishFailure() {
        return journal.update(batch -> TurnLifecycle.end(batch, "model-failure"));
    }

    @Override
    public StepOutcome finishCancelled() {
        var active = opState().orElseThrow();
        if (active.phase().kind() == OpState.PhaseKind.TOOLS) {
            return tools.advance(true);
        }
        return journal.update(batch -> TurnLifecycle.end(batch, "cancelled"));
    }

    /** 会话身份、数据权限和已验收流式正文的接收端。 */
    public record Session(String sessionKey, String agentId, Actor actor, DataScope scope, Consumer<String> textDeltas) {
        public Session(String sessionKey, String agentId, Actor actor, DataScope scope) {
            this(sessionKey, agentId, actor, scope, ignored -> { });
        }

        public Session {
            SpiChecks.text(sessionKey, "sessionKey");
            SpiChecks.text(agentId, "agentId");
            SpiChecks.require(actor != null && scope != null && textDeltas != null, "session");
        }
    }

    /** 内核运行端口，可在冷恢复时复用账本和版本目录并更换驱动实例。 */
    public record Services(EventStore store, RevisionPinResolver revisions, ContentBlobStore blobs, ModelAdapter model,
                           ModelProviderCatalog providers, HrmsGateway hrms, ApprovalRouter approvals, Aes256Gcm cipher, Clock clock) {
        public Services {
            SpiChecks.require(store != null && revisions != null && blobs != null && model != null
                    && hrms != null && approvals != null && cipher != null && clock != null, "runtime.services");
        }
    }
}
