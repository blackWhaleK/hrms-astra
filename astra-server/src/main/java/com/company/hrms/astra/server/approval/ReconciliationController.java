package com.company.hrms.astra.server.approval;

import com.company.hrms.astra.core.SessionRuntime;
import com.company.hrms.astra.core.SessionRuntime.Reconciliation;
import com.company.hrms.astra.ledger.DecisionSnapshot;
import com.company.hrms.astra.ledger.DecisionSnapshot.ReconciliationOutcome;
import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.protocol.ErrorCode;
import com.company.hrms.astra.server.identity.IdentityDirectory.Identity;
import com.company.hrms.astra.server.identity.RlzyIdentityFilter;
import com.company.hrms.astra.spi.SpiChecks;
import com.company.hrms.astra.store.pg.PgEventStore;
import com.company.hrms.astra.store.pg.mapper.ReconciliationMapper;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Clock;
import java.util.List;
import java.util.Map;

/** 管理员未知结果对账入口，保护权限并将决定交由账本原子提交。 */
@RestController
@RequestMapping("/api/v1/admin/reconcile")
public final class ReconciliationController {
    private static final int MAX_PAGE_SIZE = 100;
    private static final String ADMIN_ROLE = "ADMIN";

    private final ReconciliationMapper reconciliations;
    private final PgEventStore store;

    public ReconciliationController(ReconciliationMapper reconciliations, PgEventStore store) {
        this.reconciliations = reconciliations;
        this.store = store;
    }

    @GetMapping
    public List<ReconciliationMapper.Item> list(@RequestParam(defaultValue = "PENDING") Queue status,
                                                @RequestParam(defaultValue = "50") int limit,
                                                @RequestParam(defaultValue = "0") int offset, HttpServletRequest request) {
        requireAdmin(request);
        SpiChecks.require(limit > 0 && limit <= MAX_PAGE_SIZE && offset >= 0, "reconciliation.pagination");
        return reconciliations.list(status == Queue.PENDING, limit, offset);
    }

    @PostMapping("/{decisionId}")
    public Result reconcile(@PathVariable String decisionId, @RequestBody Input input, HttpServletRequest request) {
        var identity = requireAdmin(request);
        var command = new Reconciliation(decisionId, identity.actor(), input.outcomeValue(),
                input.revisionValue(), input.reasonValue());
        String sessionKey = reconciliations.sessionKey(decisionId)
                .orElseThrow(() -> new AstraException(ErrorCode.E_FORBIDDEN, "目标不是可访问的未知结果对账单"));
        try {
            var committed = SessionRuntime.reconcileExisting(store, sessionKey, Clock.systemUTC(), command);
            return new Result(decisionId, committed.revision(), committed.status());
        } catch (AstraException failure) {
            if (failure.detail().containsKey(PgEventStore.HEAD_MOVED)) {
                throw new AstraException(ErrorCode.E_VERIFICATION_REQUIRED, "对账状态已变化，请刷新", Map.of(), failure);
            }
            throw failure;
        }
    }

    private static Identity requireAdmin(HttpServletRequest request) {
        var identity = RlzyIdentityFilter.requireIdentity(request);
        if (!identity.actor().roles().contains(ADMIN_ROLE)) {
            throw new AstraException(ErrorCode.E_FORBIDDEN, "当前身份无权对账");
        }
        return identity;
    }

    /** 管理端待处理与历史对账队列。 */
    public enum Queue { PENDING, COMPLETED }

    /** 保留 JSON 原始类型，拒绝浮点修订号、枚举序号和非字符串说明。 */
    public record Input(JsonNode expectedRevision, JsonNode outcome, JsonNode reason) {
        int revisionValue() {
            SpiChecks.require(expectedRevision != null && expectedRevision.isIntegralNumber()
                    && expectedRevision.canConvertToInt(), "expectedRevision");
            return expectedRevision.intValue();
        }

        ReconciliationOutcome outcomeValue() {
            SpiChecks.require(outcome != null && outcome.isTextual(), "outcome");
            try {
                return ReconciliationOutcome.valueOf(outcome.textValue());
            } catch (IllegalArgumentException cause) {
                throw new AstraException(ErrorCode.E_RELATION, "未知对账结论", Map.of(), cause);
            }
        }

        String reasonValue() {
            SpiChecks.require(reason != null && reason.isTextual(), "reason");
            return reason.textValue();
        }
    }

    /** 已提交的修订和终态，供管理端刷新列表。 */
    public record Result(String decisionId, int revision, DecisionSnapshot.Status status) {
    }
}
