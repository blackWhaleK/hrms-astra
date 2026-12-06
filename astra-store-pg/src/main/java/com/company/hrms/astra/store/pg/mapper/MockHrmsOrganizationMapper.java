package com.company.hrms.astra.store.pg.mapper;

import org.apache.ibatis.annotations.Mapper;

import java.util.List;

/** Mock HRMS 组织和员工数据访问，由 MyBatis 代理管理会话。 */
@Mapper
public interface MockHrmsOrganizationMapper {
    void seedDepartments();

    void seedEmployees();

    void seedHrbpDepartments();

    Employee findEmployee(String rlzyId);

    List<String> findSubordinates(String rlzyId);

    List<String> findManagedDepartments(String rlzyId);

    List<Department> departments();

    /** 组织树节点快照，可跨线程共享。 */
    record Department(String deptId, String name, String parentDeptId) {
    }

    /** 员工行快照，调用者在输出前须裁剪个人字段。 */
    record Employee(String rlzyId, String name, String deptId, String deptName, String managerRlzyId,
                    String role, String jobTitle, String phone, String identityNumber) {
        @Override
        public String toString() {
            return "Employee[rlzyId=" + rlzyId + "]";
        }
    }
}
