package com.company.hrms.astra.protocol;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;

/** 事件携带的不可变员工身份与角色快照，可在多个账本读者间共享。 */
public record Actor(
        @JsonProperty("rlzy_id") String rlzyId,
        String name,
        String deptId,
        String deptName,
        List<String> roles
) {
    public Actor {
        ProtocolFields.requireText(rlzyId, "rlzy_id");
        ProtocolFields.requireText(name, "name");
        ProtocolFields.require(roles != null, "roles");
        roles.forEach(role -> ProtocolFields.requireText(role, "roles"));
        roles = List.copyOf(roles);
    }
}
