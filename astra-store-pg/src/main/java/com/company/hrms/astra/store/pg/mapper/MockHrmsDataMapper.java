package com.company.hrms.astra.store.pg.mapper;

import com.company.hrms.astra.spi.hrms.HrmsGateway.ReceiptLookup;
import com.company.hrms.astra.spi.hrms.HrmsGateway.WriteRequest;
import com.fasterxml.jackson.databind.JsonNode;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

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

    Payload searchEmployees(DirectoryQuery query);

    Payload headcount(DirectoryQuery query);

    Payload leaveBalance(String rlzyId);

    Payload leaveRecords(EmployeeDates query);

    Payload attendance(EmployeeDates query);

    Payload teamOverview(@Param("rlzyIds") List<String> rlzyIds, @Param("workDate") LocalDate workDate);

    Payload payslip(@Param("rlzyId") String rlzyId, @Param("payMonth") LocalDate payMonth);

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

    /** 业务查询结果，以防御性副本隔离可变 JSON 节点。 */
    record Payload(JsonNode value) {
        public Payload {
            value = value.deepCopy();
        }

        @Override
        public JsonNode value() {
            return value.deepCopy();
        }

        @Override
        public String toString() {
            return "MockHrmsPayload";
        }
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
