package com.company.hrms.astra.store.db;

import com.company.hrms.astra.spi.hrms.HrmsGateway.WriteOperation;
import com.company.hrms.astra.store.db.approval.ApprovalGroup;
import com.company.hrms.astra.store.db.approval.ApprovalRule;
import com.company.hrms.astra.store.db.approval.DbApprovalStore;
import com.company.hrms.astra.store.db.mapper.MockHrmsDataMapper;
import com.company.hrms.astra.store.db.mapper.MockHrmsOrganizationMapper;

import java.util.Arrays;
import java.util.List;

/** 显式初始化 Mock HRMS，跨副本并发启动时以主键保护既有数据。实例可共享。 */
public final class DbMockHrmsSeed {
    private static final String MOCK_APPROVAL_GROUP = "mock-hr-approvers";
    private static final String SEED_ADMIN = "RL000001";
    private static final String SEED_HRBP = "RL000007";

    private final MockHrmsOrganizationMapper organization;
    private final MockHrmsDataMapper data;
    private final DbApprovalStore approvals;

    DbMockHrmsSeed(MockHrmsOrganizationMapper organization, MockHrmsDataMapper data, DbApprovalStore approvals) {
        this.organization = organization;
        this.data = data;
        this.approvals = approvals;
    }

    public void initialize() {
        // 汇报链和 HRBP 管辖关系随人员一起提交，避免读到半套种子数据。
        approvals.inConfigurationTransaction(() -> {
            organization.seedDepartments();
            organization.seedEmployees();
            organization.seedHrbpDepartments();
            data.seedLeave();
            data.seedLeaveRecords();
            data.seedAttendance();
            data.seedPayslips();
            seedApprovals();
            return null;
        });
    }

    private void seedApprovals() {
        var group = new ApprovalGroup(MOCK_APPROVAL_GROUP, "模拟 HR 审批组", "模拟业务写操作审批", true);
        var members = List.of(approvalMember(SEED_ADMIN), approvalMember(SEED_HRBP));
        var rules = Arrays.stream(WriteOperation.values()).map(WriteOperation::toolName).map(tool ->
                new ApprovalRule("mock-" + tool, null, tool, null, group.groupId(), ApprovalRule.DEFAULT_PRIORITY,
                        ApprovalRule.DEFAULT_EXPIRY_HOURS, ApprovalRule.DEFAULT_FORBID_SELF_APPROVAL, true)).toList();
        approvals.initializeDefaults(group, members, rules, SEED_ADMIN);
    }

    private ApprovalGroup.Member approvalMember(String rlzyId) {
        var employee = organization.findEmployee(rlzyId);
        return new ApprovalGroup.Member(MOCK_APPROVAL_GROUP, employee.rlzyId(), employee.name(), employee.deptName());
    }
}
