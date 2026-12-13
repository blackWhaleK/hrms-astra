package com.company.hrms.astra.store.db.approval;

import com.company.hrms.astra.spi.SpiChecks;
import com.fasterxml.jackson.annotation.JsonProperty;

/** 审批组的不可变管理配置。 */
public record ApprovalGroup(String groupId, String name, String description, boolean enabled) {
    static final int ID_LENGTH = 64;
    private static final int NAME_LENGTH = 128;
    private static final int DESCRIPTION_LENGTH = 512;

    public ApprovalGroup {
        description = description == null ? "" : description;
        text(groupId, "groupId", ID_LENGTH);
        text(name, "name", NAME_LENGTH);
        SpiChecks.require(description.codePointCount(0, description.length()) <= DESCRIPTION_LENGTH
                && description.indexOf(0) < 0, "description");
    }

    static void text(String value, String field, int limit) {
        SpiChecks.text(value, field);
        SpiChecks.require(value.codePointCount(0, value.length()) <= limit
                && value.chars().noneMatch(Character::isISOControl), field);
    }

    /** 已由 HRMS 确认的成员标识和展示字段。 */
    public record Member(String groupId, @JsonProperty("rlzy_id") String rlzyId, String name, String deptName) {
        public Member {
            text(groupId, "groupId", ID_LENGTH);
            text(rlzyId, "rlzy_id", ID_LENGTH);
            text(name, "name", NAME_LENGTH);
            if (deptName != null) {
                text(deptName, "deptName", NAME_LENGTH);
            }
        }
    }
}
