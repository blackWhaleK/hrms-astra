package com.company.hrms.astra.server.admin;

import com.company.hrms.astra.spi.SpiChecks;
import com.company.hrms.astra.store.pg.mapper.AdminReportMapper;
import com.company.hrms.astra.store.pg.mapper.AdminReportMapper.Audit;
import com.company.hrms.astra.store.pg.mapper.AdminReportMapper.AuditQuery;
import com.company.hrms.astra.store.pg.mapper.AdminReportMapper.Usage;
import com.company.hrms.astra.store.pg.mapper.AdminReportMapper.UsageQuery;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Set;

/** 管理看板只查询部门级用量和固定字段审计，账本原文独立授权。 */
@RestController
@RequestMapping("/api/v1/admin")
public final class AdminReportController {
    private static final ZoneId BUSINESS_ZONE = ZoneId.of("Asia/Shanghai");
    private static final int DEFAULT_RANGE_DAYS = 30;
    private static final int MAX_RANGE_DAYS = 366;
    private static final int MAX_PAGE_SIZE = 100;
    private static final Set<String> AUDIT_NUMBERS = Set.of("revision", "priority", "expiresInHours");
    private static final Set<String> AUDIT_FLAGS = Set.of("enabled", "forbidSelfApproval");
    private static final Set<String> AUDIT_IDENTIFIERS = Set.of("agentId", "toolName", "groupId", "requesterDeptId",
            "decisionId", "sessionKey", "effectId", "outcome", "version", "visibility", "result");
    private final AdminReportMapper reports;

    public AdminReportController(AdminReportMapper reports) {
        this.reports = reports;
    }

    @GetMapping("/usage")
    public List<Usage> usage(@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                             @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                             @RequestParam(required = false) String deptId, @RequestParam(required = false) String agentId,
                             @RequestParam(required = false) String model, @RequestParam(defaultValue = "50") int limit,
                             @RequestParam(defaultValue = "0") int offset) {
        LocalDate end = to == null ? LocalDate.now(BUSINESS_ZONE) : to;
        LocalDate start = from == null ? end.minusDays(DEFAULT_RANGE_DAYS - 1L) : from;
        SpiChecks.require(!start.isAfter(end) && ChronoUnit.DAYS.between(start, end) < MAX_RANGE_DAYS, "usage.range");
        SpiChecks.require(limit > 0 && limit <= MAX_PAGE_SIZE && offset >= 0, "usage.pagination");
        return reports.usage(new UsageQuery(start, end, deptId, agentId, model, limit, offset));
    }

    @GetMapping("/audit")
    public List<Audit> audit(@RequestParam(required = false) Long beforeId, @RequestParam(required = false) String targetType,
                             @RequestParam(defaultValue = "50") int limit) {
        SpiChecks.require(limit > 0 && limit <= MAX_PAGE_SIZE && (beforeId == null || beforeId > 0), "audit.pagination");
        return reports.audit(new AuditQuery(beforeId, targetType, limit)).stream().map(AdminReportController::redact).toList();
    }

    private static Audit redact(Audit row) {
        var detail = JsonNodeFactory.instance.objectNode();
        row.detail().fields().forEachRemaining(field -> {
            if (allowed(field.getKey(), field.getValue())) {
                detail.set(field.getKey(), field.getValue());
            }
        });
        return new Audit(row.id(), row.rlzyId(), row.action(), row.targetType(), row.targetId(), detail, row.createdAt());
    }

    private static boolean allowed(String name, JsonNode value) {
        if (AUDIT_NUMBERS.contains(name)) {
            return value.isIntegralNumber();
        }
        if (AUDIT_FLAGS.contains(name)) {
            return value.isBoolean();
        }
        return AUDIT_IDENTIFIERS.contains(name) && value.isTextual()
                && value.textValue().matches("[A-Za-z0-9_./:@-]{1,128}")
                && !value.textValue().matches("[0-9]{11,19}[Xx]?");
    }
}
