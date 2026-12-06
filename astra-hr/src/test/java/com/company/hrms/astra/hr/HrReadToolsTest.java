package com.company.hrms.astra.hr;

import com.company.hrms.astra.hr.gateway.MockHrmsGateway;
import com.company.hrms.astra.hr.plugin.HrAttendancePlugin;
import com.company.hrms.astra.hr.plugin.HrPayrollPlugin;
import com.company.hrms.astra.hr.plugin.HrPolicyPlugin;
import com.company.hrms.astra.hr.plugin.HrProfilePlugin;
import com.company.hrms.astra.hr.security.FieldMask;
import com.company.hrms.astra.protocol.Actor;
import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.protocol.ErrorCode;
import com.company.hrms.astra.spi.plugin.PluginDefinition;
import com.company.hrms.astra.spi.tool.Sensitivity;
import com.company.hrms.astra.spi.tool.ToolInvocation;
import com.company.hrms.astra.spi.tool.ToolResult;
import com.company.hrms.astra.store.pg.PgMockHrmsSeed;
import com.company.hrms.astra.store.pg.mapper.MockHrmsDataMapper;
import com.company.hrms.astra.store.pg.mapper.MockHrmsOrganizationMapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

class HrReadToolsTest {
    private static final JsonNodeFactory JSON = JsonNodeFactory.instance;

    @Test
    void registersElevenReadToolsAndSeparatesL4FromTheModelResult() throws Exception {
        try (var database = new HrTestDatabase(); var context = database.open(); var index = new HrTestIndex()) {
            context.getBean(PgMockHrmsSeed.class).initialize();
            var gateway = new MockHrmsGateway(context.getBean(MockHrmsOrganizationMapper.class),
                    context.getBean(MockHrmsDataMapper.class),
                    Clock.fixed(Instant.parse("2026-12-06T12:00:00Z"), ZoneOffset.UTC));
            var profile = new HrProfilePlugin(gateway);
            var payroll = new HrPayrollPlugin(gateway);
            var attendance = new HrAttendancePlugin(gateway);
            var policy = new HrPolicyPlugin(index.service());
            assertThat(List.of(profile, payroll, attendance, policy)).allSatisfy(PluginDefinition::from);
            assertThat(List.of(profile, payroll, attendance, policy).stream().flatMap(plugin -> plugin.tools().stream()))
                    .hasSize(11).allSatisfy(tool -> assertThat(tool.meta().readOnly()).isTrue());
            Actor manager = gateway.getIdentity("RL000003").orElseThrow().actor();
            var employee = profile.tools().stream().filter(tool -> tool.name().equals("hr_employee_profile"))
                    .findFirst().orElseThrow();
            var result = employee.handler().execute(new ToolInvocation("s", manager, "profile",
                    JSON.objectNode().put("target_rlzy_id", "RL000011"), null));
            assertThat(result.summaryText()).contains("000****0011").contains("\"identity_number\":\"****\"")
                    .doesNotContain("00000000011", "000000000000000011");

            var payslip = payroll.tools().get(0);
            assertThat(payslip.meta().sensitivity()).isEqualTo(Sensitivity.L4);
            var args = JSON.objectNode().put("pay_month", "2026-11");
            var slip = payslip.handler().execute(new ToolInvocation("s", manager, "pay", args, null));
            assertThat(slip.summaryText()).isEqualTo(ToolResult.CONFIDENTIAL_SUMMARY).doesNotContainPattern("[0-9]");
            assertThat(slip.uiDetails().path("net_pay").decimalValue()).isPositive();
            assertThat(new ObjectMapper().writeValueAsString(slip)).doesNotContain("net_pay", "gross_pay");
            assertThatExceptionOfType(AstraException.class).isThrownBy(() -> payslip.handler().execute(
                    new ToolInvocation("s", manager, "other", args.put("target_rlzy_id", "RL000011"), null)))
                    .satisfies(failure -> assertThat(failure.code()).isEqualTo(ErrorCode.E_DATA_SCOPE));
        }
    }

    @Test
    void masksNestedFieldsInEveryArrayElementWithoutMutatingTheInput() throws Exception {
        var data = new ObjectMapper().readTree("""
                [{"person":{"contacts":[{"phone":"12345678901"},{"phone":"98765432101"}],"id":"123456789012345678"}},
                 {"person":{"contacts":[{"phone":45678901234}],"id":"234567890123456789"}}]
                """);
        var masked = FieldMask.apply(data, List.of(
                new FieldMask.Rule(List.of("person", "contacts", "phone"), FieldMask.Kind.PHONE),
                new FieldMask.Rule(List.of("person", "id"), FieldMask.Kind.IDENTITY_NUMBER)), false);
        assertThat(masked.toString()).contains("123****8901", "987****2101")
                .doesNotContain("12345678901", "45678901234", "123456789012345678", "234567890123456789");
        assertThat(data.at("/0/person/contacts/0/phone").asText()).isEqualTo("12345678901");
    }
}
