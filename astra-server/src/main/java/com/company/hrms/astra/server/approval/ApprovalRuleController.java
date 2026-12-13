package com.company.hrms.astra.server.approval;

import com.company.hrms.astra.spi.SpiChecks;
import com.company.hrms.astra.store.db.approval.ApprovalRule;
import com.company.hrms.astra.store.db.approval.DbApprovalStore;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

import static com.company.hrms.astra.server.identity.RlzyIdentityFilter.requireIdentity;

/** 由身份过滤器保护的审批规则管理接口，变更与审计在同一 GaussDB 事务内提交。 */
@RestController
@RequestMapping("/api/v1/admin/approval-rules")
public final class ApprovalRuleController {
    private final DbApprovalStore approvals;

    public ApprovalRuleController(DbApprovalStore approvals) {
        this.approvals = approvals;
    }

    @GetMapping
    public List<ApprovalRule> rules() {
        return approvals.rules();
    }

    @GetMapping("/{ruleId}")
    public ApprovalRule rule(@PathVariable String ruleId) {
        return approvals.rule(ruleId);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public ApprovalRule create(@RequestBody RuleInput input, HttpServletRequest request) {
        return approvals.saveRule(input.toRule(input.ruleId()), requireIdentity(request).actor().rlzyId(), true);
    }

    @PutMapping("/{ruleId}")
    public ApprovalRule update(@PathVariable String ruleId, @RequestBody RuleInput input, HttpServletRequest request) {
        SpiChecks.require(input.ruleId() == null || ruleId.equals(input.ruleId()), "ruleId");
        return approvals.saveRule(input.toRule(ruleId), requireIdentity(request).actor().rlzyId(), false);
    }

    @DeleteMapping("/{ruleId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable String ruleId, HttpServletRequest request) {
        approvals.deleteRule(ruleId, requireIdentity(request).actor().rlzyId());
    }

    /** 完整审批规则请求，省略可选策略字段时沿用 V1 默认值。 */
    public record RuleInput(String ruleId, String agentId, String toolName, String requesterDeptId, String groupId,
                            Integer priority, Integer expiresInHours, Boolean forbidSelfApproval, Boolean enabled) {
        ApprovalRule toRule(String id) {
            return new ApprovalRule(id, agentId, toolName, requesterDeptId, groupId,
                    priority == null ? ApprovalRule.DEFAULT_PRIORITY : priority,
                    expiresInHours == null ? ApprovalRule.DEFAULT_EXPIRY_HOURS : expiresInHours,
                    forbidSelfApproval == null ? ApprovalRule.DEFAULT_FORBID_SELF_APPROVAL : forbidSelfApproval,
                    !Boolean.FALSE.equals(enabled));
        }
    }
}
