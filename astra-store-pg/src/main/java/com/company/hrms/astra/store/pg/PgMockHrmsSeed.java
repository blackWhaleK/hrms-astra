package com.company.hrms.astra.store.pg;

import com.company.hrms.astra.store.pg.mapper.MockHrmsDataMapper;
import com.company.hrms.astra.store.pg.mapper.MockHrmsOrganizationMapper;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** 显式初始化 Mock HRMS，跨副本并发启动时以主键保护既有数据。实例可共享。 */
public final class PgMockHrmsSeed {
    private final MockHrmsOrganizationMapper organization;
    private final MockHrmsDataMapper data;
    private final TransactionTemplate transactions;

    PgMockHrmsSeed(MockHrmsOrganizationMapper organization, MockHrmsDataMapper data, PlatformTransactionManager manager) {
        this.organization = organization;
        this.data = data;
        this.transactions = new TransactionTemplate(manager);
    }

    public void initialize() {
        // 汇报链和 HRBP 管辖关系随人员一起提交，避免读到半套种子数据。
        transactions.executeWithoutResult(transaction -> {
            organization.seedDepartments();
            organization.seedEmployees();
            organization.seedHrbpDepartments();
            data.seedLeave();
            data.seedLeaveRecords();
            data.seedAttendance();
            data.seedPayslips();
        });
    }
}
