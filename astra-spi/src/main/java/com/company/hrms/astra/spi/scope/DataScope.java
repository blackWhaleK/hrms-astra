package com.company.hrms.astra.spi.scope;

import com.company.hrms.astra.spi.SpiChecks;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.Map;
import java.util.Set;

/** 当前身份的不可变行级权限快照，判定时只使用已由可信 HRMS 解析的数据。 */
public sealed interface DataScope permits DataScope.Self, DataScope.Subordinates, DataScope.DeptSet, DataScope.All {

    Kind kind();

    boolean allowsTarget(String targetRlzyId);

    /** 目标部门须由管理员全域授权或 HRMS 已确认的部门集合覆盖。 */
    default boolean allowsDepartment(String deptId) {
        return SpiChecks.hasText(deptId) && (this instanceof All || this instanceof DeptSet set && set.deptIds().contains(deptId));
    }

    /** 角色经上层权限策略映射后的四种数据范围。 */
    enum Kind {
        SELF,
        SUBORDINATES,
        DEPT_SET,
        ALL
    }

    /** 普通员工只允许访问本人。 */
    record Self(@JsonProperty("rlzy_id") String rlzyId) implements DataScope {
        public Self {
            SpiChecks.text(rlzyId, "rlzy_id");
        }

        @Override
        public Kind kind() {
            return Kind.SELF;
        }

        @Override
        public boolean allowsTarget(String targetRlzyId) {
            return rlzyId.equals(targetRlzyId);
        }
    }

    /** 允许部门经理访问本人及 HRMS 已解析的管辖员工。 */
    record Subordinates(@JsonProperty("rlzy_id") String rlzyId, Set<String> subordinateRlzyIds) implements DataScope {
        public Subordinates {
            SpiChecks.text(rlzyId, "rlzy_id");
            subordinateRlzyIds = SpiChecks.names(subordinateRlzyIds, "subordinateRlzyIds");
        }

        @Override
        public Kind kind() {
            return Kind.SUBORDINATES;
        }

        @Override
        public boolean allowsTarget(String targetRlzyId) {
            return SpiChecks.hasText(targetRlzyId)
                    && (rlzyId.equals(targetRlzyId) || subordinateRlzyIds.contains(targetRlzyId));
        }
    }

    /** HRBP 只允许访问已确认归属授权部门的员工，未知归属一律拒绝。 */
    record DeptSet(Set<String> deptIds, Map<String, String> departmentByRlzyId) implements DataScope {
        public DeptSet {
            deptIds = SpiChecks.names(deptIds, "deptIds");
            SpiChecks.require(departmentByRlzyId != null, "departmentByRlzyId");
            departmentByRlzyId.forEach((rlzyId, deptId) -> {
                SpiChecks.text(rlzyId, "rlzy_id");
                SpiChecks.text(deptId, "deptId");
            });
            departmentByRlzyId = Map.copyOf(departmentByRlzyId);
        }

        @Override
        public Kind kind() {
            return Kind.DEPT_SET;
        }

        @Override
        public boolean allowsTarget(String targetRlzyId) {
            if (!SpiChecks.hasText(targetRlzyId)) {
                return false;
            }
            String deptId = departmentByRlzyId.get(targetRlzyId);
            return deptId != null && deptIds.contains(deptId);
        }
    }

    /** 行级不限部门，仍要求目标身份存在可用标识。 */
    record All() implements DataScope {
        @Override
        public Kind kind() {
            return Kind.ALL;
        }

        @Override
        public boolean allowsTarget(String targetRlzyId) {
            return SpiChecks.hasText(targetRlzyId);
        }
    }
}
