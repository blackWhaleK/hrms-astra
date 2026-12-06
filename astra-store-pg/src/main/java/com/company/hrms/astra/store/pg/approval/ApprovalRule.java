package com.company.hrms.astra.store.pg.approval;

import com.company.hrms.astra.spi.SpiChecks;

/** 不可变路由规则，三个可空匹配字段分别表示对该维度通配。 */
public record ApprovalRule(String ruleId, String agentId, String toolName, String requesterDeptId,
                           String groupId, int priority, int expiresInHours,
                           boolean forbidSelfApproval, boolean enabled) {
    public static final int DEFAULT_PRIORITY = 100;
    public static final int DEFAULT_EXPIRY_HOURS = 24;
    public static final boolean DEFAULT_FORBID_SELF_APPROVAL = true;

    public ApprovalRule {
        ApprovalGroup.text(ruleId, "ruleId", ApprovalGroup.ID_LENGTH);
        ApprovalGroup.text(groupId, "groupId", ApprovalGroup.ID_LENGTH);
        optionalId(agentId, "agentId");
        optionalId(toolName, "toolName");
        optionalId(requesterDeptId, "requesterDeptId");
        SpiChecks.require(expiresInHours > 0, "expiresInHours");
    }

    private static void optionalId(String value, String field) {
        if (value != null) {
            ApprovalGroup.text(value, field, ApprovalGroup.ID_LENGTH);
        }
    }

    /** 传给路由查询的可信请求上下文。 */
    public record Match(String agentId, String toolName, String requesterDeptId) {
    }
}
