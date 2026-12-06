package com.company.hrms.astra.hr;

import com.company.hrms.astra.hr.gateway.MockHrmsGateway;
import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.protocol.ErrorCode;
import com.company.hrms.astra.spi.hrms.HrmsGateway.ReadOperation;
import com.company.hrms.astra.spi.hrms.HrmsGateway.ReadRequest;
import com.company.hrms.astra.spi.hrms.HrmsGateway.ReceiptLookup;
import com.company.hrms.astra.spi.hrms.HrmsGateway.WriteOperation;
import com.company.hrms.astra.spi.hrms.HrmsGateway.WriteRequest;
import com.company.hrms.astra.spi.scope.DataScope;
import com.company.hrms.astra.store.pg.PgMockHrmsSeed;
import com.company.hrms.astra.store.pg.mapper.MockHrmsDataMapper;
import com.company.hrms.astra.store.pg.mapper.MockHrmsOrganizationMapper;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

class MockHrmsGatewayTest {
    private static final JsonNodeFactory JSON = JsonNodeFactory.instance;
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-06T12:00:00Z"), ZoneOffset.UTC);

    @Test
    void clipsDirectoryAggregatesBeforeReturningRowsAndEnforcesPayslipSelf() {
        try (var database = new HrTestDatabase(); var context = database.open()) {
            context.getBean(PgMockHrmsSeed.class).initialize();
            var gateway = new MockHrmsGateway(context.getBean(MockHrmsOrganizationMapper.class),
                    context.getBean(MockHrmsDataMapper.class), CLOCK);

            assertThat(gateway.scopeFor("RL000009").kind()).isEqualTo(DataScope.Kind.SELF);
            assertThat(gateway.scopeFor("RL000003").kind()).isEqualTo(DataScope.Kind.SUBORDINATES);
            assertThat(gateway.scopeFor("RL000007").kind()).isEqualTo(DataScope.Kind.DEPT_SET);
            var report = gateway.read(read("RL000007", ReadOperation.HEADCOUNT_REPORT));
            assertThat(report).extracting(row -> row.path("dept_id").asText()).containsExactly("D02", "D03");
            assertThat(gateway.read(read("RL000009", ReadOperation.EMPLOYEE_SEARCH)))
                    .extracting(row -> row.path("rlzy_id").asText()).containsExactly("RL000009");
            assertThat(gateway.read(read("RL000007", ReadOperation.ORG_TREE))).hasSize(2);
            assertThat(gateway.read(read("RL000009", ReadOperation.LEAVE_BALANCE))).hasSize(3);
            assertThat(gateway.read(read("RL000009", ReadOperation.PAYSLIP)).path("net_pay").decimalValue())
                    .isPositive();
            assertThat(gateway.read(read("RL000003", ReadOperation.TEAM_OVERVIEW)).path("headcount").asInt())
                    .isGreaterThan(1);
            assertThat(gateway.read(read("RL000003", ReadOperation.ATTENDANCE_RECORDS)))
                    .extracting(row -> row.path("status").asText()).contains("LATE");
            assertThat(gateway.read(read("RL000004", ReadOperation.ATTENDANCE_RECORDS)))
                    .extracting(row -> row.path("status").asText()).contains("MISSING_PUNCH");
            assertThatExceptionOfType(AstraException.class).isThrownBy(() -> gateway.read(
                    new ReadRequest("RL000003", ReadOperation.EMPLOYEE_PROFILE, "RL000004", JSON.objectNode())))
                    .satisfies(failure -> assertThat(failure.code()).isEqualTo(ErrorCode.E_DATA_SCOPE));
            assertThatExceptionOfType(AstraException.class).isThrownBy(() -> gateway.read(
                    new ReadRequest("RL000001", ReadOperation.PAYSLIP, "RL000004", JSON.objectNode())))
                    .satisfies(failure -> assertThat(failure.code()).isEqualTo(ErrorCode.E_DATA_SCOPE));
        }
    }

    @Test
    void retrievesTheOriginalReceiptUsingTheSameActorOperationAndEffectId() {
        try (var database = new HrTestDatabase(); var context = database.open()) {
            context.getBean(PgMockHrmsSeed.class).initialize();
            var gateway = new MockHrmsGateway(context.getBean(MockHrmsOrganizationMapper.class),
                    context.getBean(MockHrmsDataMapper.class), CLOCK);

            var request = new WriteRequest("RL000009", WriteOperation.LEAVE_APPLY, "RL000009",
                    "effect-1", JSON.objectNode().put("days", 2));
            var receipt = gateway.write(request);
            assertThat(gateway.write(request)).isEqualTo(receipt);
            assertThat(gateway.findReceiptByIdempotencyKey(
                    new ReceiptLookup("RL000009", WriteOperation.LEAVE_APPLY, "effect-1"))).contains(receipt);
            assertThat(gateway.findReceiptByIdempotencyKey(
                    new ReceiptLookup("RL000010", WriteOperation.LEAVE_APPLY, "effect-1"))).isEmpty();
            assertThatExceptionOfType(AstraException.class).isThrownBy(() -> gateway.write(
                    new WriteRequest("RL000009", WriteOperation.LEAVE_APPLY, null, "effect-1", JSON.objectNode())))
                    .satisfies(failure -> assertThat(failure.code()).isEqualTo(ErrorCode.E_RELATION));
        }
    }

    private static ReadRequest read(String rlzyId, ReadOperation operation) {
        return new ReadRequest(rlzyId, operation, rlzyId, JSON.objectNode());
    }
}
