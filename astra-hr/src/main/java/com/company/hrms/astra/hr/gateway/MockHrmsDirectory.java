package com.company.hrms.astra.hr.gateway;

import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.protocol.ErrorCode;
import com.company.hrms.astra.spi.hrms.HrmsGateway.Identity;
import com.company.hrms.astra.spi.scope.DataScope;
import com.company.hrms.astra.store.pg.mapper.MockHrmsDataMapper;
import com.company.hrms.astra.store.pg.mapper.MockHrmsOrganizationMapper;
import com.company.hrms.astra.store.pg.mapper.MockHrmsOrganizationMapper.Employee;

import java.util.HashMap;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

final class MockHrmsDirectory {
    private final MockHrmsOrganizationMapper organization;
    private final MockHrmsDataMapper data;
    private final Set<String> administrators;

    MockHrmsDirectory(MockHrmsOrganizationMapper organization, MockHrmsDataMapper data, Set<String> administrators) {
        this.organization = organization;
        this.data = data;
        this.administrators = Set.copyOf(administrators);
    }

    Employee requireEmployee(String rlzyId) {
        Employee employee = organization.findEmployee(rlzyId);
        if (employee == null) {
            throw denied();
        }
        return employee;
    }

    Identity identity(Employee employee) {
        var roles = employee.role().equals("ADMIN") || !administrators.contains(employee.rlzyId())
                ? List.of(employee.role()) : List.of(employee.role(), "ADMIN");
        return new Identity(employee.rlzyId(), employee.name(), employee.deptId(), employee.deptName(),
                roles, employee.managerRlzyId());
    }

    Access access(Employee employee) {
        String rlzyId = employee.rlzyId();
        if (administrators.contains(rlzyId)) {
            return new Access(new DataScope.All(), data.findAllEmployeeIds());
        }
        return switch (employee.role()) {
            case "ADMIN" -> new Access(new DataScope.All(), data.findAllEmployeeIds());
            case "HRBP" -> departmentAccess(rlzyId);
            case "MANAGER" -> subordinateAccess(rlzyId);
            default -> new Access(new DataScope.Self(rlzyId), List.of(rlzyId));
        };
    }

    private Access departmentAccess(String rlzyId) {
        var departments = organization.findManagedDepartments(rlzyId);
        var membership = new HashMap<String, String>();
        for (var employee : data.findEmployeesInDepartments(departments)) {
            membership.put(employee.rlzyId(), employee.deptId());
        }
        var scope = new DataScope.DeptSet(Set.copyOf(departments), membership);
        return new Access(scope, membership.keySet().stream().sorted().toList());
    }

    private Access subordinateAccess(String rlzyId) {
        var reports = Set.copyOf(organization.findSubordinates(rlzyId));
        var visible = new ArrayList<>(reports);
        visible.add(rlzyId);
        return new Access(new DataScope.Subordinates(rlzyId, reports), visible.stream().sorted().toList());
    }

    static AstraException denied() {
        return new AstraException(ErrorCode.E_DATA_SCOPE, "目标员工超出管辖范围");
    }

    record Access(DataScope scope, List<String> rlzyIds) {
        Access {
            rlzyIds = List.copyOf(rlzyIds);
        }
    }
}
