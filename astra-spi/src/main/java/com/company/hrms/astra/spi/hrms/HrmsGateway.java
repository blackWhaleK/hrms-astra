package com.company.hrms.astra.spi.hrms;

import com.company.hrms.astra.protocol.Actor;
import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.protocol.ErrorCode;
import com.company.hrms.astra.spi.SpiChecks;
import com.company.hrms.astra.spi.scope.DataScope;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.JsonNode;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** HRMS 业务适配端口，供模拟网关与真实 HTTP 网关共享身份及幂等语义。 */
public interface HrmsGateway {

    Optional<Identity> getIdentity(String rlzyId);

    /** 返回由 HRMS 确认的下属标识集合，供权限层冻结行级范围。 */
    Set<String> listSubordinateRlzyIds(String rlzyId);

    /** 返回可信 HRBP 授权快照。未接入范围目录时必须拒绝授权。 */
    default DataScope.DeptSet hrbpScope(String rlzyId) {
        throw new AstraException(ErrorCode.E_SEAM_MISSING, "HRBP 数据范围不可用");
    }

    /** 返回业务数据给代码工具处理，工资条明细只允许进入工具的加密界面明细。 */
    JsonNode read(ReadRequest request);

    /** 下游使用 effectId 作为 Idempotency-Key。只有已确认未执行的业务拒绝可由 rejectedWrite 表示。 */
    WriteReceipt write(WriteRequest request);

    /** 对原幂等键查单。空结果表示尚无确认，运行时须保留未知结果围栏。 */
    Optional<WriteReceipt> findReceiptByIdempotencyKey(ReceiptLookup lookup);

    /** 仅当下游已确认没有执行副作用时使用，避免把技术故障错误结算为拒绝。 */
    static AstraException rejectedWrite(ErrorCode code) {
        return new AstraException(code, "HRMS 已拒绝申请，未创建业务单据。", Map.of("effect", "none"));
    }

    static boolean isRejectedWrite(AstraException failure) {
        return "none".equals(failure.detail().get("effect"));
    }

    /** HRMS 返回的员工身份与直属经理关联，可投影为协议 Actor。 */
    record Identity(
            @JsonProperty("rlzy_id") String rlzyId,
            String name,
            String deptId,
            String deptName,
            List<String> roles,
            @JsonProperty("manager_rlzy_id") String managerRlzyId
    ) {
        public Identity {
            var actor = new Actor(rlzyId, name, deptId, deptName, roles);
            roles = actor.roles();
            if (managerRlzyId != null) {
                SpiChecks.text(managerRlzyId, "manager_rlzy_id");
            }
        }

        public Actor actor() {
            return new Actor(rlzyId, name, deptId, deptName, roles);
        }
    }

    /** HRMS 只读业务范围，制度检索使用独立的检索适配层。 */
    enum ReadOperation {
        MY_PROFILE,
        ORG_TREE,
        EMPLOYEE_SEARCH,
        EMPLOYEE_PROFILE,
        HEADCOUNT_REPORT,
        LEAVE_BALANCE,
        LEAVE_RECORDS,
        ATTENDANCE_RECORDS,
        TEAM_OVERVIEW,
        PAYSLIP
    }

    /** 已授权的只读请求，搜索类请求可以没有单个目标员工。 */
    record ReadRequest(
            @JsonProperty("rlzy_id") String rlzyId,
            ReadOperation operation,
            @JsonProperty("target_rlzy_id") String targetRlzyId,
            JsonNode arguments
    ) {
        public ReadRequest {
            SpiChecks.text(rlzyId, "rlzy_id");
            SpiChecks.require(operation != null, "operation");
            if (targetRlzyId != null) {
                SpiChecks.text(targetRlzyId, "target_rlzy_id");
            }
            // L4 查询仅限本人，额外保留在适配器入口的强约束。
            if (operation == ReadOperation.PAYSLIP && !rlzyId.equals(targetRlzyId)) {
                throw new AstraException(ErrorCode.E_DATA_SCOPE, "工资条只允许本人查询",
                        Map.of("field", "target_rlzy_id"));
            }
            arguments = SpiChecks.jsonObject(arguments, "arguments");
        }

        @Override
        public JsonNode arguments() {
            return arguments.deepCopy();
        }
    }

    /** 首期规格允许的标准 HRMS 写操作。 */
    enum WriteOperation {
        CONTACT_UPDATE("hr_contact_update"),
        ONBOARDING_CREATE("hr_onboarding_create"),
        TRANSFER_APPLY("hr_transfer_apply"),
        LEAVE_APPLY("hr_leave_apply"),
        ATTENDANCE_CORRECTION_APPLY("hr_attendance_correction_apply");

        public static final String TARGET_DEPT_ID = "target_dept_id";

        private final String toolName;

        WriteOperation(String toolName) {
            this.toolName = toolName;
        }

        public String toolName() {
            return toolName;
        }

        /** 入职校验目的部门，调岗同时校验现有员工和目的部门。 */
        public boolean allows(DataScope scope, String targetRlzyId, JsonNode arguments) {
            if (this != ONBOARDING_CREATE && !scope.allowsTarget(targetRlzyId)) {
                return false;
            }
            return (this != ONBOARDING_CREATE && this != TRANSFER_APPLY)
                    || scope.allowsDepartment(arguments.path(TARGET_DEPT_ID).textValue());
        }
    }

    /** 已批准的外部写请求，身份和幂等键由运行时注入。 */
    record WriteRequest(
            @JsonProperty("rlzy_id") String rlzyId,
            WriteOperation operation,
            @JsonProperty("target_rlzy_id") String targetRlzyId,
            String effectId,
            JsonNode arguments
    ) {
        public WriteRequest {
            SpiChecks.text(rlzyId, "rlzy_id");
            SpiChecks.require(operation != null, "operation");
            if (targetRlzyId != null) {
                SpiChecks.text(targetRlzyId, "target_rlzy_id");
            }
            SpiChecks.text(effectId, "effectId");
            arguments = SpiChecks.jsonObject(arguments, "arguments");
        }

        @Override
        public JsonNode arguments() {
            return arguments.deepCopy();
        }
    }

    /** 查询既有写入结果时使用同一身份与原 effectId。 */
    record ReceiptLookup(@JsonProperty("rlzy_id") String rlzyId, WriteOperation operation, String effectId) {
        public ReceiptLookup {
            SpiChecks.text(rlzyId, "rlzy_id");
            SpiChecks.require(operation != null, "operation");
            SpiChecks.text(effectId, "effectId");
        }
    }

    /** 已由下游确认的业务单据标识与状态。 */
    record WriteReceipt(String receiptId, String status) {
        public WriteReceipt {
            SpiChecks.text(receiptId, "receiptId");
            SpiChecks.text(status, "status");
        }
    }
}
