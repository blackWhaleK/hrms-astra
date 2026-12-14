package com.company.hrms.astra.store.db;

import com.company.hrms.astra.core.AgentRevision;
import com.company.hrms.astra.core.ApprovalRouter;
import com.company.hrms.astra.core.InboxManager;
import com.company.hrms.astra.core.RevisionPinResolver;
import com.company.hrms.astra.core.SessionRuntime;
import com.company.hrms.astra.protocol.Actor;
import com.company.hrms.astra.protocol.Aes256Gcm;
import com.company.hrms.astra.protocol.Trust;
import com.company.hrms.astra.spi.hrms.HrmsGateway;
import com.company.hrms.astra.spi.loop.LoopContext.InputBoundary;
import com.company.hrms.astra.spi.loop.StepOutcome;
import com.company.hrms.astra.spi.model.ModelAdapter;
import com.company.hrms.astra.spi.model.ModelMessage;
import com.company.hrms.astra.spi.model.ModelResponse;
import com.company.hrms.astra.spi.model.ModelToolCall;
import com.company.hrms.astra.spi.scope.DataScope;
import com.company.hrms.astra.spi.tool.DeferLoading;
import com.company.hrms.astra.spi.tool.ReplayPolicy;
import com.company.hrms.astra.spi.tool.Sensitivity;
import com.company.hrms.astra.spi.tool.ToolDef;
import com.company.hrms.astra.spi.tool.ToolMeta;
import com.company.hrms.astra.spi.tool.ToolResult;
import com.company.hrms.astra.spi.tool.ToolSchema;
import com.fasterxml.jackson.databind.JsonNode;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static com.company.hrms.astra.store.db.DbTestEvents.*;
import static org.assertj.core.api.Assertions.assertThat;

final class DbRuntimeFixture {
    static final Actor APPROVER = new Actor("RL02", "审批员", "D1", "部门", List.of("HR"));
    private static final String PAYSLIP = "hr_payslip";
    private static final String LEAVE = "hr_leave_apply";
    final Aes256Gcm cipher = new Aes256Gcm(new byte[32]);
    final Gateway gateway = new Gateway();
    private final DbContentBlobStore blobs;

    DbRuntimeFixture(DbTestDatabase database) {
        blobs = database.contentBlobs();
    }

    SessionRuntime runtime(DbEventStore store, RevisionPinResolver versions, ModelAdapter model) {
        ApprovalRouter approvals = request -> Optional.of(new ApprovalRouter.Route("group", Set.of(APPROVER.rlzyId()),
                Duration.ofHours(1), true));
        var settings = new SessionRuntime.Session(SESSION, "hr", OWNER, new DataScope.Self(OWNER.rlzyId()), ignored -> { });
        return new SessionRuntime(settings, new SessionRuntime.Services(store, versions, blobs, model, null, gateway,
                approvals, cipher, Clock.systemUTC()));
    }

    RevisionPinResolver versions(int... versions) {
        var resolver = new RevisionPinResolver();
        var catalog = new AgentRevision.Catalog(List.of(payslip(), leave()), List.of(), List.of());
        for (int version : versions) {
            resolver.publish(new AgentRevision(new AgentRevision.Key("hr", version),
                    new AgentRevision.Model("model-v" + version, false, 8), "员工助手", catalog));
        }
        return resolver;
    }

    static void start(SessionRuntime runtime, String command) {
        assertThat(runtime.enqueue(new InboxManager.Command("client", command, InboxManager.Kind.PROMPT, "查工资和请假")))
                .isTrue();
        assertThat(runtime.claimInput(InputBoundary.NEXT_TURN)).isTrue();
        assertThat(runtime.checkpoint()).isEqualTo(StepOutcome.RUNNING);
    }

    static ModelResponse toolRequests() {
        var calls = List.of(new ModelToolCall("payslip", PAYSLIP, "{}"),
                new ModelToolCall("leave", LEAVE, "{\"days\":2}"));
        return new ModelResponse(new ModelMessage.Assistant("", calls), ModelResponse.FinishReason.TOOL_CALLS, null);
    }

    static ModelResponse text() {
        return new ModelResponse(new ModelMessage.Assistant("已处理", List.of()), ModelResponse.FinishReason.STOP, null);
    }

    private static AgentRevision.Tool payslip() {
        var tool = new ToolDef(new ToolSchema(PAYSLIP, "查询工资条", object().put("type", "object")),
                new ToolMeta(true, false, false, ReplayPolicy.SAFE, Sensitivity.L4, Set.of(), Set.of(), DeferLoading.EAGER, 2),
                call -> ToolResult.confidential(object().put("amount", 51234)));
        return new AgentRevision.Tool(tool, null);
    }

    private AgentRevision.Tool leave() {
        var schema = object().put("type", "object");
        schema.putObject("properties").putObject("days").put("type", "integer");
        schema.putArray("required").add("days");
        var tool = new ToolDef(new ToolSchema(LEAVE, "申请请假", schema),
                new ToolMeta(false, false, true, ReplayPolicy.NEVER, Sensitivity.L1, Set.of(), Set.of(), DeferLoading.EAGER, 2),
                call -> {
                    var request = new HrmsGateway.WriteRequest(call.actor().rlzyId(), HrmsGateway.WriteOperation.LEAVE_APPLY,
                            call.actor().rlzyId(), call.effectId(), call.arguments());
                    return new ToolResult(gateway.write(request).receiptId(), Trust.TRUSTED, null);
                });
        return new AgentRevision.Tool(tool, HrmsGateway.WriteOperation.LEAVE_APPLY);
    }

    static final class Gateway implements HrmsGateway {
        private WriteRequest lastWrite;

        WriteRequest lastWrite() {
            return lastWrite;
        }

        @Override
        public Optional<Identity> getIdentity(String rlzyId) {
            return Optional.empty();
        }

        @Override
        public Set<String> listSubordinateRlzyIds(String rlzyId) {
            return Set.of();
        }

        @Override
        public JsonNode read(ReadRequest request) {
            throw new UnsupportedOperationException();
        }

        @Override
        public WriteReceipt write(WriteRequest request) {
            assertThat(lastWrite).isNull();
            lastWrite = request;
            return new WriteReceipt("receipt-1", "accepted");
        }

        @Override
        public Optional<WriteReceipt> findReceiptByIdempotencyKey(ReceiptLookup lookup) {
            throw new AssertionError("正常写入无需查单");
        }
    }
}
