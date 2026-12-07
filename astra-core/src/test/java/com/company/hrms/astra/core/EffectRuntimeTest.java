package com.company.hrms.astra.core;

import com.company.hrms.astra.protocol.Aes256Gcm;
import com.company.hrms.astra.protocol.ErrorCode;
import com.company.hrms.astra.protocol.OpState;
import com.company.hrms.astra.protocol.Trust;
import com.company.hrms.astra.spi.hrms.HrmsGateway;
import com.company.hrms.astra.spi.tool.*;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static com.company.hrms.astra.protocol.EventTypes.*;
import static org.assertj.core.api.Assertions.assertThat;

class EffectRuntimeTest {
    @Test
    void settlesConfirmedRejectionWithoutLookupOrUnknownFence() {
        var journal = RevisionPinResolverTest.journal();
        open(journal);
        var gateway = new Gateway();
        var service = new DecisionService(journal, request -> Optional.of(route()), Clock.systemUTC());
        var runtime = new EffectRuntime(journal, gateway, service);
        var write = new AgentRevision.Tool(tool(false, args -> {
            assertThat(journal.load().state().effects()).containsKey(args.effectId());
            throw HrmsGateway.rejectedWrite(ErrorCode.E_FORBIDDEN);
        }), HrmsGateway.WriteOperation.LEAVE_APPLY);
        var invocation = new ToolExecution(write, "call", CoreJson.object(), new ToolExecution.Target("RL01", "args"));

        var execution = runtime.execute(invocation);
        assertThat(execution.outcome()).isEqualTo(EffectRuntime.Outcome.FAILED);
        assertThat(execution.errorCode()).isEqualTo(ErrorCode.E_FORBIDDEN);
        journal.update(batch -> {
            runtime.settle(batch, invocation, execution);
            new ToolResults(new Aes256Gcm(new byte[32])).complete(batch, invocation, execution);
            return null;
        });

        var snapshot = journal.load();
        assertThat(snapshot.events()).anySatisfy(row -> {
            assertThat(row.event().type()).isEqualTo(TOOL_RESULT);
            assertThat(row.event().data().path("errorCode").asText()).isEqualTo("E_FORBIDDEN");
        });
        assertThat(snapshot.events()).anySatisfy(row -> {
            assertThat(row.event().type()).isEqualTo(EFFECT_SETTLED);
            assertThat(row.event().data().path("outcome").asText()).isEqualTo("failed");
        });
        assertThat(gateway.lookup).isNull();
        assertThat(snapshot.state().decisions()).isEmpty();
        assertThat(UncertainEffectFence.blocked(snapshot.state(), invocation)).isFalse();
    }

    @Test
    void commitsIntentBeforeWriteAndFencesUnknownUntilReadVerification() {
        var journal = RevisionPinResolverTest.journal();
        open(journal);
        var key = new AtomicReference<String>();
        var gateway = new Gateway();
        var service = new DecisionService(journal, request -> Optional.of(route()), Clock.systemUTC());
        var runtime = new EffectRuntime(journal, gateway, service);
        var write = new AgentRevision.Tool(tool(false, args -> {
            assertThat(journal.load().state().effects()).containsKey(args.effectId());
            key.set(args.effectId());
            throw new IllegalStateException("模拟超时");
        }), HrmsGateway.WriteOperation.LEAVE_APPLY);
        var target = new ToolExecution.Target("RL01", "args");
        var invocation = new ToolExecution(write, "call", CoreJson.object(), target);
        var execution = runtime.execute(invocation);
        assertThat(gateway.lookup.effectId()).isEqualTo(key.get());
        assertThat(gateway.lookup.operation()).isEqualTo(HrmsGateway.WriteOperation.LEAVE_APPLY);
        assertThat(execution.outcome()).isEqualTo(EffectRuntime.Outcome.UNKNOWN);

        journal.update(batch -> {
            runtime.settle(batch, invocation, execution);
            batch.add(TOOL_RESULT, CoreJson.object().put("toolUseId", "call"));
            ProgramCounter.mark(batch, OpState.PhaseKind.TOOLS);
            return null;
        });
        var state = journal.load().state();
        assertThat(state.decisions().values().iterator().next().request().kind().name()).isEqualTo("UNKNOWN_OUTCOME");
        assertThat(UncertainEffectFence.blocked(state, invocation)).isTrue();

        var future = Clock.offset(Clock.systemUTC(), Duration.ofDays(2));
        var sweeper = new DecisionService(journal, request -> Optional.of(route()), future);
        journal.update(batch -> {
            sweeper.expireDue(batch);
            return null;
        });
        assertThat(journal.load().state().decisions().values().iterator().next().status().name()).isEqualTo("PENDING");

        journal.update(batch -> {
            var reader = new AgentRevision.Tool(tool(true, call -> new ToolResult("已核验", Trust.TRUSTED, null)), null);
            UncertainEffectFence.verify(batch, new ToolExecution(reader, "verify", CoreJson.object(), target));
            return null;
        });
        assertThat(UncertainEffectFence.blocked(journal.load().state(), invocation)).isFalse();
    }

    @Test
    void fencesAWriteWithoutAReceiptAdapterAndNeverReplaysItsHandler() {
        var journal = RevisionPinResolverTest.journal();
        open(journal);
        var attempts = new AtomicInteger();
        var gateway = new Gateway();
        var service = new DecisionService(journal, request -> Optional.of(route()), Clock.systemUTC());
        var runtime = new EffectRuntime(journal, gateway, service);
        var write = new AgentRevision.Tool(tool(false, true, request -> {
            attempts.incrementAndGet();
            assertThat(request.effectId()).isNotBlank();
            throw new IllegalStateException("模拟外部 HTTP 超时");
        }), null);
        var invocation = new ToolExecution(write, "call", CoreJson.object(), new ToolExecution.Target("RL01", "args"));

        var first = runtime.execute(invocation);
        var recovered = runtime.execute(invocation);
        assertThat(first.outcome()).isEqualTo(EffectRuntime.Outcome.UNKNOWN);
        assertThat(recovered.outcome()).isEqualTo(EffectRuntime.Outcome.UNKNOWN);
        assertThat(recovered.intent().effectId()).isEqualTo(first.intent().effectId());
        assertThat(attempts).hasValue(1);
        assertThat(gateway.lookup).isNull();

        journal.update(batch -> {
            runtime.settle(batch, invocation, recovered);
            batch.add(TOOL_RESULT, CoreJson.object().put("toolUseId", "call"));
            ProgramCounter.mark(batch, OpState.PhaseKind.TOOLS);
            return null;
        });
        assertThat(UncertainEffectFence.blocked(journal.load().state(), invocation)).isTrue();
    }

    private static void open(SessionJournal journal) {
        var resolver = new RevisionPinResolver();
        resolver.publish(RevisionPinResolverTest.revision(3));
        journal.update(batch -> {
            resolver.start("hr", batch);
            batch.add(STEP_START, CoreJson.object().put("step", 1));
            batch.add(TOOL_CALL, CoreJson.object().put("toolUseId", "call").put("toolName", "write"));
            ProgramCounter.mark(batch, OpState.PhaseKind.TOOLS);
            return null;
        });
    }

    private static ToolDef tool(boolean read, ToolHandler handler) {
        return tool(read, false, handler);
    }

    private static ToolDef tool(boolean read, boolean outward, ToolHandler handler) {
        return new ToolDef(new ToolSchema(read ? "read" : "write", "操作", CoreJson.object()),
                new ToolMeta(read, false, outward, read ? ReplayPolicy.SAFE : ReplayPolicy.NEVER, Sensitivity.L1,
                        Set.of(), read ? Set.of() : Set.of("read"), DeferLoading.EAGER, 2), handler);
    }

    private static ApprovalRouter.Route route() {
        return new ApprovalRouter.Route("reconcile", Set.of("RL02"), Duration.ofHours(1), true);
    }

    private static final class Gateway implements HrmsGateway {
        private ReceiptLookup lookup;

        public Optional<Identity> getIdentity(String rlzyId) {
            return Optional.empty();
        }

        public Set<String> listSubordinateRlzyIds(String rlzyId) {
            return Set.of();
        }

        public JsonNode read(ReadRequest request) {
            throw new UnsupportedOperationException();
        }

        public WriteReceipt write(WriteRequest request) {
            throw new UnsupportedOperationException();
        }

        public Optional<WriteReceipt> findReceiptByIdempotencyKey(ReceiptLookup request) {
            lookup = request;
            return Optional.empty();
        }
    }
}
