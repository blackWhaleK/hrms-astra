package com.company.hrms.astra.core;

import com.company.hrms.astra.ledger.LedgerSnapshot;
import com.company.hrms.astra.protocol.OpState;
import com.company.hrms.astra.protocol.Origin;
import com.company.hrms.astra.protocol.Trust;
import com.company.hrms.astra.spi.loop.StepOutcome;
import com.company.hrms.astra.spi.model.ModelAdapter;
import com.company.hrms.astra.spi.model.ModelMessage;
import com.company.hrms.astra.spi.model.ModelRequest;
import com.company.hrms.astra.spi.model.ModelResponse;
import com.company.hrms.astra.spi.model.ModelToolCall;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.function.BiConsumer;

import static com.company.hrms.astra.protocol.EventTypes.*;

final class ModelStep {
    private final SessionJournal journal;
    private final Ports ports;

    ModelStep(SessionJournal journal, Ports ports) {
        this.journal = journal;
        this.ports = ports;
    }

    StepOutcome respond(boolean compact) {
        var plan = journal.update(batch -> plan(batch, compact));
        ModelResponse response;
        var chunks = new ArrayList<String>();
        try {
            response = Objects.requireNonNull(ports.model().respond(plan.request(), chunks::add));
        } catch (RuntimeException failure) {
            return journal.update(batch -> {
                ProgramCounter.mark(batch, OpState.PhaseKind.FAILURE);
                return StepOutcome.RUNNING;
            });
        }
        var accepted = journal.update(batch -> {
            // 用量与响应处理同批提交。纠偏、压缩和取消也可能消耗实际网关用量。
            recordUsage(batch, plan, response.usage());
            return accept(batch, response, compact);
        });
        // 格式纠偏和取消时丢弃未验收的推理正文，避免客户端看到随后作废的输出。
        if (accepted.assistantSeq() > 0 && !chunks.isEmpty()) {
            ports.textDeltas().accept(accepted.assistantSeq(), List.copyOf(chunks));
        }
        return accepted.outcome();
    }

    private PlannedRequest plan(SessionJournal.Batch batch, boolean compact) {
        var identity = journal.identity();
        var revision = ports.revisions().resolve(identity.agentId(), batch.prior());
        List<ModelMessage> history = ModelHistory.read(batch.prior());
        var plan = ports.prompts().compose(revision, identity.actor(), batch.prior(), history);
        if (compact) {
            var compactHistory = new ArrayList<>(history);
            compactHistory.add(new ModelMessage.User("请只用简短正文概括已完成的对话和已确认结果。"));
            var request = new ModelRequest(plan.request().model(), plan.request().promptSections(), compactHistory,
                    List.of(), false);
            plan = new PromptComposer.Plan(request, java.util.Map.of(), java.util.Map.of());
        }
        return new PlannedRequest(plan.request(), PromptComposer.record(batch, revision, plan, ports.blobs()));
    }

    private static void recordUsage(SessionJournal.Batch batch, PlannedRequest plan, ModelResponse.Usage usage) {
        if (usage == null) {
            return;
        }
        var data = CoreJson.object().put("requestSeq", plan.seq()).put("model", plan.request().model())
                .put("inputTokens", usage.inputTokens()).put("outputTokens", usage.outputTokens());
        batch.add(COST_LEDGER, data, List.of(plan.seq()));
    }

    private static Accepted accept(SessionJournal.Batch batch, ModelResponse response, boolean compact) {
        if (ProgramCounter.read(batch.prior()).orElseThrow().control().status() == OpState.ControlStatus.CANCEL_REQUESTED) {
            return Accepted.withoutText(TurnLifecycle.end(batch, "cancelled"));
        }
        if (compact) {
            return acceptCompaction(batch, response);
        }
        var correction = VerifierT0.correction(response);
        if (correction.isPresent()) {
            return Accepted.withoutText(correct(batch, correction.get()));
        }
        var calls = uniqueCalls(batch, response.message().toolCalls());
        long assistantSeq = batch.nextSeq();
        addAssistant(batch, response.message().text(), calls);
        if (calls.isEmpty()) {
            return new Accepted(TurnLifecycle.end(batch, "completed"), assistantSeq);
        }
        for (var call : calls) {
            batch.add(new SessionJournal.Body(TOOL_CALL, callData(call), Origin.MODEL, Trust.TRUSTED), null, null, null);
        }
        ProgramCounter.mark(batch, OpState.PhaseKind.TOOLS);
        return new Accepted(StepOutcome.RUNNING, assistantSeq);
    }

    private static Accepted acceptCompaction(SessionJournal.Batch batch, ModelResponse response) {
        if (VerifierT0.correction(response).isPresent() || !response.message().toolCalls().isEmpty()
                || response.message().text().isBlank()) {
            ProgramCounter.mark(batch, OpState.PhaseKind.FAILURE);
            return Accepted.withoutText(StepOutcome.RUNNING);
        }
        // 摘要仍是模型派生数据；taint 由账本保持，不能借压缩清洗不可信来源。
        batch.add(new SessionJournal.Body(COMPACTION_SUMMARY,
                CoreJson.object().put("summaryText", response.message().text()), Origin.MODEL, Trust.UNTRUSTED),
                null, null, null);
        return Accepted.withoutText(TurnLifecycle.nextStep(batch));
    }

    private static StepOutcome correct(SessionJournal.Batch batch, String reason) {
        int turn = batch.state().lastTurn();
        if (corrected(batch.prior(), turn)) {
            addAssistant(batch, "暂时无法完成回答，请缩小问题范围后重试。", List.of());
            return TurnLifecycle.end(batch, reason);
        }
        batch.add(new SessionJournal.Body(ASSISTANT_MESSAGE, CoreJson.object().put("correction", reason)
                .put("turn", turn), Origin.SYSTEM, Trust.TRUSTED), null, null, null);
        return TurnLifecycle.nextStep(batch);
    }

    private static boolean corrected(LedgerSnapshot ledger, int turn) {
        return ledger.events().stream().map(row -> row.event()).anyMatch(event -> {
            if (!ASSISTANT_MESSAGE.equals(event.type())) {
                return false;
            }
            var data = event.data();
            return data.has("correction") && data.path("turn").asInt() == turn;
        });
    }

    private static void addAssistant(SessionJournal.Batch batch, String text, List<ModelToolCall> calls) {
        var data = CoreJson.object().put("text", text);
        if (!calls.isEmpty()) {
            var nodes = data.putArray("toolCalls");
            calls.forEach(call -> nodes.add(callData(call)));
        }
        batch.add(new SessionJournal.Body(ASSISTANT_MESSAGE, data, Origin.MODEL, Trust.TRUSTED), null, null, null);
    }

    private static List<ModelToolCall> uniqueCalls(SessionJournal.Batch batch, List<ModelToolCall> calls) {
        var used = new HashSet<>(batch.state().openTurn().toolUseIds());
        var unique = new ArrayList<ModelToolCall>();
        for (var call : calls) {
            String id = call.toolUseId();
            int counter = 0;
            while (!used.add(id)) {
                id = "astra_" + batch.nextSeq() + "_" + (++counter);
            }
            unique.add(new ModelToolCall(id, call.name(), call.rawArguments()));
        }
        return unique;
    }

    private static ObjectNode callData(ModelToolCall call) {
        return CoreJson.object().put("toolUseId", call.toolUseId()).put("toolName", call.name())
                .put("rawArguments", call.rawArguments());
    }

    record Ports(RevisionPinResolver revisions, PromptComposer prompts, ContentBlobStore blobs,
                 ModelAdapter model, BiConsumer<Long, List<String>> textDeltas) {
    }

    private record PlannedRequest(ModelRequest request, long seq) {
    }

    private record Accepted(StepOutcome outcome, long assistantSeq) {
        static Accepted withoutText(StepOutcome outcome) {
            return new Accepted(outcome, 0);
        }
    }
}
