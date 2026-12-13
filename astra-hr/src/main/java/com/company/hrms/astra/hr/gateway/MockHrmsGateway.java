package com.company.hrms.astra.hr.gateway;

import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.protocol.ErrorCode;
import com.company.hrms.astra.protocol.JcsCanonicalizer;
import com.company.hrms.astra.spi.hrms.HrmsGateway;
import com.company.hrms.astra.spi.scope.DataScope;
import com.company.hrms.astra.store.db.mapper.MockHrmsDataMapper.DirectoryQuery;
import com.company.hrms.astra.store.db.mapper.MockHrmsDataMapper.EmployeeDates;
import com.company.hrms.astra.store.db.mapper.MockHrmsDataMapper;
import com.company.hrms.astra.store.db.mapper.MockHrmsOrganizationMapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import org.springframework.dao.DuplicateKeyException;

import java.time.Clock;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static com.company.hrms.astra.hr.gateway.MockHrmsDirectory.denied;

/** GaussDB 模拟 HRMS。以可信目录解析数据范围，可跨会话共享。 */
public final class MockHrmsGateway implements HrmsGateway {
    private static final JsonMapper ROWS = new JsonMapper();
    private static final JsonNodeFactory JSON = JsonNodeFactory.instance;
    private static final int SEARCH_LIMIT = 35;
    private static final int MAX_DATE_RANGE_DAYS = 366;
    private static final int DEFAULT_LOOKBACK_DAYS = 30;

    private final MockHrmsOrganizationMapper organization;
    private final MockHrmsDataMapper data;
    private final MockHrmsDirectory directory;
    private final Clock clock;

    public MockHrmsGateway(MockHrmsOrganizationMapper organization, MockHrmsDataMapper data, Clock clock) {
        this(organization, data, clock, Set.of());
    }

    public MockHrmsGateway(MockHrmsOrganizationMapper organization, MockHrmsDataMapper data, Clock clock,
                           Set<String> administrators) {
        this.organization = Objects.requireNonNull(organization);
        this.data = Objects.requireNonNull(data);
        this.directory = new MockHrmsDirectory(organization, data, administrators);
        this.clock = Objects.requireNonNull(clock);
    }

    @Override
    public Optional<Identity> getIdentity(String rlzyId) {
        return Optional.ofNullable(organization.findEmployee(rlzyId)).map(directory::identity);
    }

    @Override
    public Set<String> listSubordinateRlzyIds(String rlzyId) {
        return Set.copyOf(organization.findSubordinates(rlzyId));
    }

    public DataScope scopeFor(String rlzyId) {
        return directory.access(directory.requireEmployee(rlzyId)).scope();
    }

    @Override
    public DataScope.DeptSet hrbpScope(String rlzyId) {
        if (scopeFor(rlzyId) instanceof DataScope.DeptSet scope) {
            return scope;
        }
        throw denied();
    }

    @Override
    public JsonNode read(ReadRequest request) {
        var arguments = request.arguments();
        String target = request.targetRlzyId() == null ? request.rlzyId() : request.targetRlzyId();
        var access = directory.access(directory.requireEmployee(request.rlzyId()));
        if (!access.scope().allowsTarget(target)) {
            throw denied();
        }
        // 自助资料和工资条的业务范围固定为本人，即使身份同时拥有更广的行级权限。
        if ((request.operation() == ReadOperation.MY_PROFILE || request.operation() == ReadOperation.PAYSLIP)
                && !request.rlzyId().equals(target)) {
            throw denied();
        }
        return switch (request.operation()) {
            case MY_PROFILE, EMPLOYEE_PROFILE -> profile(target);
            case ORG_TREE -> organizationTree(access);
            case EMPLOYEE_SEARCH -> ROWS.valueToTree(data.searchEmployees(directoryQuery(access, arguments)));
            case HEADCOUNT_REPORT -> ROWS.valueToTree(data.headcount(directoryQuery(access, arguments)));
            case LEAVE_BALANCE -> ROWS.valueToTree(data.leaveBalance(target));
            case LEAVE_RECORDS -> ROWS.valueToTree(data.leaveRecords(employeeDates(target, arguments)));
            case ATTENDANCE_RECORDS -> ROWS.valueToTree(data.attendance(employeeDates(target, arguments)));
            case TEAM_OVERVIEW -> ROWS.valueToTree(data.teamOverview(access.rlzyIds(), date(arguments, "work_date",
                    LocalDate.now(clock))));
            case PAYSLIP -> ROWS.valueToTree(data.payslip(target, payMonth(arguments)));
        };
    }

    @Override
    public WriteReceipt write(WriteRequest request) {
        var access = directory.access(directory.requireEmployee(request.rlzyId()));
        String target = request.targetRlzyId() == null ? request.rlzyId() : request.targetRlzyId();
        if (!request.operation().allows(access.scope(), target, request.arguments())) {
            throw denied();
        }
        // 键由外层生成，冲突后只核对原请求，禁止覆盖已确认的业务单据。
        try {
            data.insertReceipt(request, UUID.randomUUID().toString());
        } catch (DuplicateKeyException duplicate) {
            // 只对同一人员、操作和原键查回已有单据，跨人冲突不能泄露回执。
            if (data.findReceipt(new ReceiptLookup(request.rlzyId(), request.operation(), request.effectId())) == null) {
                throw new AstraException(ErrorCode.E_RELATION, "幂等键已绑定到不同的业务请求", Map.of(), duplicate);
            }
        }
        var lookup = new ReceiptLookup(request.rlzyId(), request.operation(), request.effectId());
        var receipt = data.findReceipt(lookup);
        if (receipt == null || !Objects.equals(receipt.targetRlzyId(), request.targetRlzyId())
                || !Arrays.equals(JcsCanonicalizer.canonicalize(receipt.arguments()),
                                  JcsCanonicalizer.canonicalize(request.arguments()))) {
            throw new AstraException(ErrorCode.E_RELATION, "幂等键已绑定到不同的业务请求");
        }
        return new WriteReceipt(receipt.receiptId(), receipt.status());
    }

    @Override
    public Optional<WriteReceipt> findReceiptByIdempotencyKey(ReceiptLookup lookup) {
        return Optional.ofNullable(data.findReceipt(lookup)).map(row -> new WriteReceipt(row.receiptId(), row.status()));
    }

    private JsonNode profile(String rlzyId) {
        var employee = directory.requireEmployee(rlzyId);
        return JSON.objectNode().put("rlzy_id", employee.rlzyId()).put("name", employee.name())
                .put("dept_id", employee.deptId()).put("dept_name", employee.deptName())
                .put("job_title", employee.jobTitle()).put("phone", employee.phone())
                .put("identity_number", employee.identityNumber());
    }

    private JsonNode organizationTree(MockHrmsDirectory.Access access) {
        var visible = new HashSet<String>();
        data.headcount(new DirectoryQuery(access.rlzyIds(), null, null, SEARCH_LIMIT))
                .forEach(row -> visible.add(row.deptId()));
        var departments = JSON.arrayNode();
        for (var department : organization.departments()) {
            if (!visible.contains(department.deptId())) {
                continue;
            }
            var node = departments.addObject().put("dept_id", department.deptId()).put("name", department.name());
            if (department.parentDeptId() != null && visible.contains(department.parentDeptId())) {
                node.put("parent_dept_id", department.parentDeptId());
            }
        }
        return departments;
    }

    private static DirectoryQuery directoryQuery(MockHrmsDirectory.Access access, JsonNode arguments) {
        return new DirectoryQuery(access.rlzyIds(), arguments.path("query").textValue(),
                arguments.path("dept_id").textValue(), SEARCH_LIMIT);
    }

    private EmployeeDates employeeDates(String target, JsonNode arguments) {
        LocalDate end = date(arguments, "end_date", LocalDate.now(clock));
        LocalDate start = date(arguments, "start_date", end.minusDays(DEFAULT_LOOKBACK_DAYS));
        if (end.isBefore(start) || ChronoUnit.DAYS.between(start, end) >= MAX_DATE_RANGE_DAYS) {
            throw new AstraException(ErrorCode.E_RELATION, "日期范围无效或超过一年");
        }
        return new EmployeeDates(target, start, end);
    }

    private LocalDate payMonth(JsonNode arguments) {
        String month = arguments.path("pay_month").textValue();
        try {
            return (month == null ? YearMonth.now(clock).minusMonths(1) : YearMonth.parse(month)).atDay(1);
        } catch (DateTimeParseException cause) {
            throw new AstraException(ErrorCode.E_RELATION, "工资月份须为 YYYY-MM", Map.of(), cause);
        }
    }

    private static LocalDate date(JsonNode arguments, String field, LocalDate fallback) {
        String value = arguments.path(field).textValue();
        try {
            return value == null ? fallback : LocalDate.parse(value);
        } catch (DateTimeParseException cause) {
            throw new AstraException(ErrorCode.E_RELATION, "日期须为 YYYY-MM-DD", Map.of("field", field), cause);
        }
    }
}
