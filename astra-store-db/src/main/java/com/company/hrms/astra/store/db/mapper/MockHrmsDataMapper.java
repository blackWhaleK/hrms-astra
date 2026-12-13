package com.company.hrms.astra.store.db.mapper;

import com.company.hrms.astra.spi.hrms.HrmsGateway.ReceiptLookup;
import com.company.hrms.astra.spi.hrms.HrmsGateway.WriteRequest;
import com.fasterxml.jackson.databind.JsonNode;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/** Mock HRMS 业务查询与幂等单据访问，由 MyBatis 管理连接。 */
@Mapper
public interface MockHrmsDataMapper {
    void seedLeave();

    void seedLeaveRecords();

    void seedAttendance();

    void seedPayslips();

    List<DepartmentMember> findEmployeesInDepartments(@Param("deptIds") List<String> deptIds);

    List<String> findAllEmployeeIds();

    List<Person> searchEmployees(DirectoryQuery query);

    List<Headcount> headcount(DirectoryQuery query);

    List<Balance> leaveBalance(String rlzyId);

    List<Leave> leaveRecords(EmployeeDates query);

    List<Attendance> attendance(EmployeeDates query);

    Overview teamOverview(@Param("rlzyIds") List<String> rlzyIds, @Param("workDate") LocalDate workDate);

    Payslip payslip(@Param("rlzyId") String rlzyId, @Param("payMonth") LocalDate payMonth);

    int insertReceipt(@Param("request") WriteRequest request, @Param("receiptId") String receiptId);

    Receipt findReceipt(ReceiptLookup lookup);

    /** 已经过权限解析的员工集合与目录查询条件。 */
    record DirectoryQuery(List<String> rlzyIds, String query, String deptId, int limit) {
        public DirectoryQuery {
            rlzyIds = List.copyOf(rlzyIds);
        }
    }

    /** 员工的闭区间日期查询。 */
    record EmployeeDates(String rlzyId, LocalDate startDate, LocalDate endDate) {
    }

    /** 权限解析使用的员工部门归属，不包含档案明细。 */
    record DepartmentMember(String rlzyId, String deptId) {
    }

    /** 按网关字段命名的只读查询投影。 */
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    record Person(String rlzyId, String name, String deptId, String deptName, String jobTitle) {
    }

    /** 按网关字段命名的只读查询投影。 */
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    record Headcount(String deptId, String deptName, long headcount) {
    }

    /** 按网关字段命名的只读查询投影。 */
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    record Balance(String leaveType, BigDecimal remainingDays) {
    }

    /** 按网关字段命名的只读查询投影。 */
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    record Leave(String recordId, String rlzyId, String leaveType, String startDate, String endDate, String status) {
    }

    /** 按网关字段命名的只读查询投影。 */
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    record Attendance(String rlzyId, String workDate, String clockIn, String clockOut, String status) {
    }

    /** 按网关字段命名的只读查询投影。 */
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    record Overview(String workDate, long headcount, long normal, long late, long missingPunch, long onLeave) {
    }

    /** 按网关字段命名的只读查询投影。 */
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    record Payslip(String rlzyId, String payMonth, BigDecimal grossPay, BigDecimal deductions, BigDecimal netPay) {
        @Override public String toString() { return "Payslip[protected]"; }
    }

    /** 查单结果保存原提交参数，以便检测重复键是否绑定了不同请求。 */
    record Receipt(String receiptId, String status, String targetRlzyId, JsonNode arguments) {
        public Receipt {
            arguments = arguments.deepCopy();
        }

        @Override
        public JsonNode arguments() {
            return arguments.deepCopy();
        }

        @Override
        public String toString() {
            return "Receipt[receiptId=" + receiptId + ", status=" + status + "]";
        }
    }
}
