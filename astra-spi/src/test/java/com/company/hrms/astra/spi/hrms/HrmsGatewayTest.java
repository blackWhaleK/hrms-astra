package com.company.hrms.astra.spi.hrms;

import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.protocol.ErrorCode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class HrmsGatewayTest {

    private static final String CALLER = "RL000001";
    private static final String MANAGER = "RL000002";
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final JsonNodeFactory NODES = JsonNodeFactory.instance;

    @Test
    void identityUsesTheAgreedJsonNamesAndSnapshotsRoles() throws Exception {
        var roles = new ArrayList<>(List.of("EMPLOYEE"));
        var identity = new HrmsGateway.Identity(CALLER, "测试员工", "D1", "测试部门", roles, MANAGER);
        roles.clear();

        String json = JSON.writeValueAsString(identity);

        assertThat(json).contains("\"rlzy_id\":\"RL000001\"", "\"manager_rlzy_id\":\"RL000002\"");
        assertThat(JSON.readValue(json, HrmsGateway.Identity.class)).isEqualTo(identity);
        assertThat(identity.actor().roles()).containsExactly("EMPLOYEE");
    }

    @Test
    void writesAndReceiptLookupsShareTheOriginalIdempotencyKey() throws Exception {
        var args = NODES.objectNode().put("days", 1);
        var write = new HrmsGateway.WriteRequest(CALLER, HrmsGateway.WriteOperation.LEAVE_APPLY, CALLER,
                "effect_01", args);
        args.removeAll();
        ((ObjectNode) write.arguments()).removeAll();
        var lookup = new HrmsGateway.ReceiptLookup(write.rlzyId(), write.operation(), write.effectId());

        assertThat(write.arguments().get("days").asInt()).isEqualTo(1);
        assertThat(lookup.effectId()).isEqualTo("effect_01");
        assertThat(lookup.operation()).isEqualTo(HrmsGateway.WriteOperation.LEAVE_APPLY);
        assertThat(JSON.readValue(JSON.writeValueAsString(lookup), HrmsGateway.ReceiptLookup.class)).isEqualTo(lookup);
        assertInvalid(() -> new HrmsGateway.ReceiptLookup(CALLER, null, "effect_01"), "operation");
        assertThat(JSON.writeValueAsString(write)).contains("\"target_rlzy_id\":\"RL000001\"");
        assertInvalid(() -> new HrmsGateway.ReceiptLookup(CALLER, write.operation(), ""), "effectId");
        assertInvalid(() -> new HrmsGateway.WriteRequest(CALLER, HrmsGateway.WriteOperation.LEAVE_APPLY, CALLER,
                null, NODES.objectNode()), "effectId");
    }

    @Test
    void onlyAllowsPayslipRequestsForTheCurrentIdentity() {
        var read = new HrmsGateway.ReadRequest(CALLER, HrmsGateway.ReadOperation.PAYSLIP, CALLER,
                NODES.objectNode());
        assertThat(read.targetRlzyId()).isEqualTo(CALLER);
        assertPayslipDenied(MANAGER);
        assertPayslipDenied(null);
    }

    private static void assertPayslipDenied(String targetRlzyId) {
        assertThatThrownBy(() -> new HrmsGateway.ReadRequest(CALLER, HrmsGateway.ReadOperation.PAYSLIP,
                targetRlzyId, NODES.objectNode())).isInstanceOfSatisfying(AstraException.class, error -> {
                    assertThat(error.code()).isEqualTo(ErrorCode.E_DATA_SCOPE);
                    assertThat(error.detail()).containsEntry("field", "target_rlzy_id");
                });
    }

    private static void assertInvalid(Runnable action, String field) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(AstraException.class,
                error -> assertThat(error.detail()).containsEntry("field", field));
    }
}
