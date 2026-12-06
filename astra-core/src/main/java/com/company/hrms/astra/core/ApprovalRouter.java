package com.company.hrms.astra.core;

import com.company.hrms.astra.ledger.DecisionSnapshot;
import com.company.hrms.astra.protocol.Actor;
import com.company.hrms.astra.spi.SpiChecks;

import java.time.Duration;
import java.util.Optional;
import java.util.Set;

/** 由业务配置提供审批或人工对账的组路由，运行时将命中结果冻结进决策账本。 */
@FunctionalInterface
public interface ApprovalRouter {
    Optional<Route> route(Request request);

    /** 当配置可变时，作答同时遵守当前组资格和决策生成时冻结的成员。 */
    default boolean isCurrentMember(String groupId, String rlzyId) {
        return true;
    }

    /** 路由上下文仅使用可信身份、本次工具及请求种类。 */
    record Request(DecisionSnapshot.Kind kind, Actor actor, String agentId, String toolName) {
    }

    /** 命中规则后的审批组成员、有效期和自批策略。 */
    record Route(String groupId, Set<String> memberRlzyIds, Duration expiry, boolean forbidSelfApproval) {
        public Route {
            SpiChecks.text(groupId, "groupId");
            memberRlzyIds = SpiChecks.names(memberRlzyIds, "memberRlzyIds");
            SpiChecks.require(!memberRlzyIds.isEmpty() && expiry != null && !expiry.isNegative() && !expiry.isZero(),
                    "approvalRoute");
        }
    }
}
