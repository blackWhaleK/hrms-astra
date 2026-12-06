package com.company.hrms.astra.server.approval;

import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.protocol.ErrorCode;
import com.company.hrms.astra.spi.SpiChecks;
import com.company.hrms.astra.spi.hrms.HrmsGateway;
import com.company.hrms.astra.store.pg.approval.ApprovalGroup;
import com.company.hrms.astra.store.pg.approval.PgApprovalStore;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.List;

import static com.company.hrms.astra.server.identity.RlzyIdentityFilter.requireIdentity;

/** 由身份过滤器保护的审批组管理接口，通过 HRMS 补全成员。控制器无请求状态。 */
@RestController
@RequestMapping("/api/v1/admin/approval-groups")
public final class ApprovalGroupController {
    private static final String RLZY_ID_FIELD = "rlzy_id";
    private static final int MAX_RLZY_ID_LENGTH = 64;
    private static final int MAX_QUERY_LENGTH = 300;

    private final PgApprovalStore approvals;
    private final HrmsGateway gateway;

    public ApprovalGroupController(PgApprovalStore approvals, HrmsGateway gateway) {
        this.approvals = approvals;
        this.gateway = gateway;
    }

    @GetMapping
    public List<ApprovalGroup> groups() {
        return approvals.groups();
    }

    @GetMapping("/{groupId}")
    public ApprovalGroup group(@PathVariable String groupId) {
        return approvals.group(groupId);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public ApprovalGroup create(@RequestBody GroupInput input, HttpServletRequest request) {
        return approvals.saveGroup(input.toGroup(input.groupId()), requireIdentity(request).actor().rlzyId(), true);
    }

    @PutMapping("/{groupId}")
    public ApprovalGroup update(@PathVariable String groupId, @RequestBody GroupInput input, HttpServletRequest request) {
        SpiChecks.require(input.groupId() == null || groupId.equals(input.groupId()), "groupId");
        return approvals.saveGroup(input.toGroup(groupId), requireIdentity(request).actor().rlzyId(), false);
    }

    @DeleteMapping("/{groupId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable String groupId, HttpServletRequest request) {
        approvals.deleteGroup(groupId, requireIdentity(request).actor().rlzyId());
    }

    @GetMapping("/{groupId}/members")
    public List<ApprovalGroup.Member> members(@PathVariable String groupId) {
        return approvals.members(groupId);
    }

    @PostMapping("/{groupId}/members")
    public ApprovalGroup.Member saveMember(@PathVariable String groupId, @RequestBody MemberInput input,
                                           HttpServletRequest request) {
        String rlzyId = input.rlzyId();
        SpiChecks.text(rlzyId, RLZY_ID_FIELD);
        SpiChecks.require(rlzyId.length() <= MAX_RLZY_ID_LENGTH && rlzyId.chars().noneMatch(Character::isISOControl),
                RLZY_ID_FIELD);
        var identity = gateway.getIdentity(rlzyId).filter(person -> rlzyId.equals(person.rlzyId()))
                .orElseThrow(() -> new AstraException(ErrorCode.E_RELATION, "HRMS 中没有该人员"));
        var member = new ApprovalGroup.Member(groupId, identity.rlzyId(), identity.name(), identity.deptName());
        return approvals.saveMember(member, requireIdentity(request).actor().rlzyId());
    }

    @DeleteMapping("/{groupId}/members/{memberRlzyId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteMember(@PathVariable String groupId, @PathVariable String memberRlzyId, HttpServletRequest request) {
        approvals.deleteMember(groupId, memberRlzyId, requireIdentity(request).actor().rlzyId());
    }

    @GetMapping("/member-candidates")
    public List<MemberCandidate> candidates(@RequestParam String query, HttpServletRequest request) {
        SpiChecks.text(query, "query");
        SpiChecks.require(query.length() <= MAX_QUERY_LENGTH && query.chars().noneMatch(Character::isISOControl), "query");
        String rlzyId = requireIdentity(request).actor().rlzyId();
        var args = JsonNodeFactory.instance.objectNode().put("query", query.strip());
        var result = gateway.read(new HrmsGateway.ReadRequest(rlzyId, HrmsGateway.ReadOperation.EMPLOYEE_SEARCH, null, args));
        if (result == null || !result.isArray()) {
            throw new AstraException(ErrorCode.E_SEAM_MISSING, "HRMS 人员搜索返回无效");
        }
        var candidates = new ArrayList<MemberCandidate>();
        for (JsonNode entry : result) {
            String candidateRlzyId = entry.path(RLZY_ID_FIELD).textValue();
            String name = entry.path("name").textValue();
            if (candidateRlzyId != null && name != null) {
                candidates.add(new MemberCandidate(candidateRlzyId, name, entry.path("dept_name").textValue()));
            }
        }
        return List.copyOf(candidates);
    }

    /** 审批组完整配置请求，更新时标识以路径为准。 */
    public record GroupInput(String groupId, String name, String description, Boolean enabled) {
        ApprovalGroup toGroup(String id) {
            return new ApprovalGroup(id, name, description, !Boolean.FALSE.equals(enabled));
        }
    }

    /** 加入审批组只需要人员标识，展示字段由 HRMS 提供。 */
    public record MemberInput(@JsonProperty(RLZY_ID_FIELD) String rlzyId) {
    }

    /** 从 HRMS 人员搜索结果中裁剪出的管理端候选数据。 */
    public record MemberCandidate(@JsonProperty(RLZY_ID_FIELD) String rlzyId, String name, String deptName) {
    }
}
