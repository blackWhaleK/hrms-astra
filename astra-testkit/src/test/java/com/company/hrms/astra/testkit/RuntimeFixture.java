package com.company.hrms.astra.testkit;

import com.company.hrms.astra.core.*;
import com.company.hrms.astra.ledger.InMemoryEventStore;
import com.company.hrms.astra.ledger.DecisionSnapshot;
import com.company.hrms.astra.loop.defaultloop.DefaultLoopFactory;
import com.company.hrms.astra.protocol.Actor;
import com.company.hrms.astra.protocol.Aes256Gcm;
import com.company.hrms.astra.protocol.Trust;
import com.company.hrms.astra.spi.hrms.HrmsGateway;
import com.company.hrms.astra.spi.loop.LoopDriver;
import com.company.hrms.astra.spi.loop.StepOutcome;
import com.company.hrms.astra.spi.model.ModelProviderCatalog;
import com.company.hrms.astra.spi.model.ModelMessage;
import com.company.hrms.astra.spi.model.ModelResponse;
import com.company.hrms.astra.spi.model.ModelToolCall;
import com.company.hrms.astra.spi.scope.DataScope;
import com.company.hrms.astra.spi.tool.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;

final class RuntimeFixture {
    static final Actor EMPLOYEE = new Actor("RL01", "员工", "D1", "部门", List.of("EMPLOYEE"));
    static final Actor APPROVER = new Actor("RL02", "审批员", "D1", "部门", List.of("HR"));
    static final String READ = "hr_leave_records";
    static final String WRITE = "hr_leave_apply";
    static final String PAY = "hr_payslip";
    static final JsonNodeFactory NODES = JsonNodeFactory.instance;

    final InMemoryEventStore store = new InMemoryEventStore();
    final InMemoryContentBlobStore blobs = new InMemoryContentBlobStore();
    final RevisionPinResolver revisions = new RevisionPinResolver();
    final ScriptedModelAdapter model = new ScriptedModelAdapter();
    final FaultInjectingHrmsGateway gateway = new FaultInjectingHrmsGateway();
    final Aes256Gcm cipher = new Aes256Gcm(new byte[32]);
    final List<String> streamed = new ArrayList<>();
    private final boolean manualApproval;
    SessionRuntime runtime;
    LoopDriver driver;

    RuntimeFixture(boolean manualApproval) {
        this.manualApproval = manualApproval;
        revisions.publish(revision(3));
        coldRestart();
    }

    AgentRevision revision(int version) {
        var catalog = new AgentRevision.Catalog(List.of(
                read(READ, HrmsGateway.ReadOperation.LEAVE_RECORDS, Sensitivity.L1, DeferLoading.EAGER),
                read(PAY, HrmsGateway.ReadOperation.PAYSLIP, Sensitivity.L4, DeferLoading.EAGER),
                write()), List.of(), List.of());
        return revision(version, catalog);
    }

    static AgentRevision revision(int version, AgentRevision.Catalog catalog) {
        return new AgentRevision(new AgentRevision.Key("hr", version), new AgentRevision.Model("model-v" + version, true, 16),
                "员工助手 v" + version, catalog);
    }

    void coldRestart() {
        coldRestart(Clock.systemUTC());
    }

    void coldRestart(Clock clock) {
        coldRestart(clock, null);
    }

    void coldRestart(Clock clock, ModelProviderCatalog providers) {
        ApprovalRouter router = request -> Optional.of(new ApprovalRouter.Route("group", Set.of(APPROVER.rlzyId()),
                Duration.ofHours(1), true));
        runtime = new SessionRuntime(new SessionRuntime.Session("session", "hr", EMPLOYEE,
                new DataScope.Self(EMPLOYEE.rlzyId()), streamed::add), new SessionRuntime.Services(
                store, revisions, blobs, model, providers, gateway, router, cipher, clock));
        driver = new DefaultLoopFactory().create(runtime);
    }

    boolean enqueue(String id, InboxManager.Kind kind, String text) {
        return runtime.enqueue(new InboxManager.Command("client", id, kind, text));
    }

    StepOutcome run() {
        for (int index = 0; index < 100; index++) {
            var outcome = driver.advance();
            // 故障注入场景由脚本扮演审批人，仍完整经过 OUTWARD 门卫。
            if (!manualApproval && outcome == StepOutcome.PARKED) {
                var pending = runtime.snapshot().state().decisions().values().stream()
                        .filter(d -> d.request().kind() == DecisionSnapshot.Kind.TOOL_APPROVAL
                                && d.status() == DecisionSnapshot.Status.PENDING).findFirst();
                if (pending.isPresent()) {
                    runtime.answer(pending.get().request().decisionId(), APPROVER, true);
                    continue;
                }
            }
            if (outcome != StepOutcome.RUNNING) {
                return outcome;
            }
        }
        throw new AssertionError("循环未在预期阶段停止");
    }

    List<JsonNode> payloads(String type) {
        return runtime.snapshot().events().stream().filter(row -> row.event().type().equals(type))
                .map(row -> row.event().data()).toList();
    }

    AgentRevision.Tool read(String name, HrmsGateway.ReadOperation operation, Sensitivity level, DeferLoading defer) {
        var def = new ToolDef(new ToolSchema(name, "读取 HR 记录", schema(false)),
                new ToolMeta(true, false, false, ReplayPolicy.SAFE, level, Set.of(), Set.of(), defer, 2), call -> {
                    String rlzyId = call.actor().rlzyId();
                    String target = call.arguments().path("target_rlzy_id").asText(rlzyId);
                    var result = gateway.read(new HrmsGateway.ReadRequest(rlzyId, operation, target, call.arguments()));
                    return level == Sensitivity.L4 ? ToolResult.confidential(result)
                            : new ToolResult(result.toString(), Trust.UNTRUSTED, null);
                });
        return new AgentRevision.Tool(def, null);
    }

    private AgentRevision.Tool write() {
        var def = new ToolDef(new ToolSchema(WRITE, "申请休假", schema(true)),
                new ToolMeta(false, false, true, ReplayPolicy.NEVER, Sensitivity.L1, Set.of(), Set.of(READ),
                        DeferLoading.EAGER, 2), call -> {
                    String rlzyId = call.actor().rlzyId();
                    var request = new HrmsGateway.WriteRequest(rlzyId, HrmsGateway.WriteOperation.LEAVE_APPLY,
                            call.arguments().path("target_rlzy_id").asText(rlzyId), call.effectId(), call.arguments());
                    return new ToolResult(gateway.write(request).receiptId(), Trust.TRUSTED, null);
                });
        return new AgentRevision.Tool(def, HrmsGateway.WriteOperation.LEAVE_APPLY);
    }

    private static ObjectNode schema(boolean write) {
        var schema = NODES.objectNode().put("type", "object").put("additionalProperties", false);
        var properties = schema.putObject("properties");
        properties.putObject("target_rlzy_id").put("type", "string");
        if (write) {
            properties.putObject("days").put("type", "integer").put("minimum", 1);
            schema.putArray("required").add("days");
        }
        return schema;
    }

    static ModelToolCall call(String id, String name, String args) {
        return new ModelToolCall(id, name, args);
    }

    static ModelResponse calls(ModelToolCall... calls) {
        return new ModelResponse(new ModelMessage.Assistant("", List.of(calls)), ModelResponse.FinishReason.TOOL_CALLS, null);
    }

    static ModelResponse says(String text) {
        return new ModelResponse(new ModelMessage.Assistant(text, List.of()), ModelResponse.FinishReason.STOP, null);
    }
}
