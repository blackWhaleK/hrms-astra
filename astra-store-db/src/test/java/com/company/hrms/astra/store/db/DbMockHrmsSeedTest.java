package com.company.hrms.astra.store.db;

import com.company.hrms.astra.store.db.mapper.MockHrmsOrganizationMapper;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class DbMockHrmsSeedTest {
    @Test
    void reinitializesSchemaWithoutChangingExistingStateOrInsertingSamples() {
        try (var database = new DbTestDatabase()) {
            var jdbc = database.jdbc();
            jdbc.sql("INSERT INTO plugin_states (plugin_id, updated_by) VALUES ('existing', 'test')").update();
            try (var second = database.startStoreContext()) {
                assertThat(second.isActive()).isTrue();
            }
            assertThat(jdbc.sql("SELECT plugin_id FROM plugin_states").query(String.class).single())
                    .isEqualTo("existing");
            assertThat(jdbc.sql("""
                    SELECT table_name FROM information_schema.tables
                    WHERE table_schema = CURRENT_SCHEMA() AND LEFT(table_name, LENGTH('mock_hrms_')) = 'mock_hrms_'
                    """).query(String.class).list())
                    .containsExactlyInAnyOrder("mock_hrms_departments", "mock_hrms_employees",
                            "mock_hrms_hrbp_departments", "mock_hrms_leave_balances", "mock_hrms_leave_records",
                            "mock_hrms_attendance_records", "mock_hrms_payslips", "mock_hrms_write_receipts");
            assertThat(jdbc.sql("SELECT COUNT(*) FROM mock_hrms_employees").query(Integer.class).single()).isZero();
        }
    }

    @Test
    void initializesSixDepartmentsAndAllEmployeesWithoutOverwritingChanges() {
        try (var database = new DbTestDatabase(); var context = database.startStoreContext()) {
            assertThat(context.containsBean("mockHrmsSeedRunner")).isFalse();
            var seed = database.mockSeed();
            seed.initialize();
            var jdbc = database.jdbc();
            jdbc.sql("UPDATE mock_hrms_employees SET name = '本地修改' WHERE rlzy_id = 'RL000035'").update();
            jdbc.sql("""
                    INSERT INTO mock_hrms_employees (rlzy_id, name, dept_id, role, job_title, phone, identity_number)
                    VALUES ('CUSTOM', '本地新增', 'D01', 'EMPLOYEE', '专员', '00000000000', '000000000000000000')
                    """).update();
            seed.initialize();

            var organization = context.getBean(MockHrmsOrganizationMapper.class);
            assertThat(organization.departments()).hasSize(6);
            assertThat(organization.findEmployee("RL000035").name()).isEqualTo("本地修改");
            assertThat(organization.findEmployee("RL000001").role()).isEqualTo("ADMIN");
            assertThat(organization.findEmployee("RL000002").managerRlzyId()).isEqualTo("RL000001");
            assertThat(organization.findEmployee("RL000007").role()).isEqualTo("HRBP");
            assertThat(organization.findEmployee("RL000009").role()).isEqualTo("EMPLOYEE");
            assertThat(organization.findSubordinates("RL000001")).hasSize(34).contains("RL000035");
            assertThat(organization.findManagedDepartments("RL000007")).containsExactly("D02", "D03");
            assertThat(jdbc.sql("SELECT COUNT(*) FROM mock_hrms_employees").query(Integer.class).single()).isEqualTo(36);
            assertThat(jdbc.sql("SELECT COUNT(*) FROM mock_hrms_payslips WHERE rlzy_id = 'CUSTOM'")
                    .query(Integer.class).single()).isZero();
        }
    }
}
