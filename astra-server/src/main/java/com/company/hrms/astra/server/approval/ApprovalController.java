package com.company.hrms.astra.server.approval;

import com.company.hrms.astra.core.SessionRuntime.ApprovalAnswer;
import com.company.hrms.astra.ledger.DecisionSnapshot;
import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.protocol.ErrorCode;
import com.company.hrms.astra.server.identity.IdentityDirectory;
import com.company.hrms.astra.server.identity.RlzyIdentityFilter;
import com.company.hrms.astra.server.runtime.SessionRunner;
import com.company.hrms.astra.server.runtime.SessionRuntimeFactory;
import com.company.hrms.astra.spi.SpiChecks;
import com.company.hrms.astra.store.pg.PgEventStore;
import com.company.hrms.astra.store.pg.mapper.DecisionIndexMapper;
import com.company.hrms.astra.store.pg.mapper.DecisionIndexMapper.ApprovalItem;
import com.company.hrms.astra.store.pg.mapper.SessionMapper;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/** 审批列表和作答入口。作答只追加会话账本，提交后异步调度执行。 */
@RestController
@RequestMapping("/api/v1/approvals")
public final class ApprovalController {
    private static final int MAX_PAGE_SIZE = 100;

    private final DecisionIndexMapper approvals;
    private final SessionMapper sessions;
    private final IdentityDirectory identities;
    private final SessionRuntimeFactory runtimes;
    private final SessionRunner runner;

    public ApprovalController(DecisionIndexMapper approvals, SessionMapper sessions, IdentityDirectory identities,
                              SessionRuntimeFactory runtimes, SessionRunner runner) {
        this.approvals = approvals;
        this.sessions = sessions;
        this.identities = identities;
        this.runtimes = runtimes;
        this.runner = runner;
    }

    @GetMapping
    public List<ApprovalItem> list(@RequestParam(defaultValue = "PENDING") Queue status,
                                   @RequestParam(defaultValue = "50") int limit,
                                   @RequestParam(defaultValue = "0") int offset, HttpServletRequest request) {
        SpiChecks.require(limit > 0 && limit <= MAX_PAGE_SIZE && offset >= 0, "approval.pagination");
        var actor = RlzyIdentityFilter.requireIdentity(request).actor();
        return approvals.listApprovals(actor.rlzyId(), status == Queue.PENDING, limit, offset);
    }

    @PostMapping("/{decisionId}/answer")
    public AnswerResult answer(@PathVariable String decisionId, @RequestBody AnswerInput input, HttpServletRequest request) {
        SpiChecks.require(input.approve() != null && input.expectedRevision() != null, "approvalAnswer");
        var actor = RlzyIdentityFilter.requireIdentity(request).actor();
        var command = new ApprovalAnswer(decisionId, actor, input.approve(), input.expectedRevision(), input.reason());
        var session = approvals.approvalSession(decisionId, actor.rlzyId()).flatMap(sessions::summary)
                .orElseThrow(() -> new AstraException(ErrorCode.E_FORBIDDEN, "当前身份无权作答"));
        var owner = identities.find(session.ownerRlzyId())
                .orElseThrow(() -> new AstraException(ErrorCode.E_SEAM_MISSING, "申请人身份暂不可用"));
        DecisionSnapshot committed;
        try {
            committed = runtimes.commands(session, owner).answer(command);
        } catch (AstraException failure) {
            if (failure.detail().containsKey(PgEventStore.HEAD_MOVED)) {
                throw new AstraException(ErrorCode.E_VERIFICATION_REQUIRED, "审批会话已变化，请刷新后作答", Map.of(), failure);
            }
            throw failure;
        }
        runner.wake(session.sessionKey(), (String) request.getAttribute(RlzyIdentityFilter.TRACE_ID));
        if (committed.status() == DecisionSnapshot.Status.EXPIRED) {
            throw new AstraException(ErrorCode.E_VERIFICATION_REQUIRED, "审批已过期");
        }
        return new AnswerResult(decisionId, committed.revision(), committed.status());
    }

    /** 展示可作答队列或已完结的组内审批。 */
    public enum Queue { PENDING, COMPLETED }

    /** 作答请求包含客户端最后读取的决策修订。 */
    public record AnswerInput(Boolean approve, Integer expectedRevision, String reason) {
    }

    /** 已持久化的决策状态，不返回业务入参或理由。 */
    public record AnswerResult(String decisionId, int revision, DecisionSnapshot.Status status) {
    }
}
