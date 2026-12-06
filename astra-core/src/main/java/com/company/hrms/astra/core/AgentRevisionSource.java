package com.company.hrms.astra.core;

import java.util.Optional;

/** 版本查询端口。活跃指针可变，精确版本查询必须始终返回同一份不可变配置。 */
public interface AgentRevisionSource {
    Optional<AgentRevision> activeRevision(String agentId);

    Optional<AgentRevision> findRevision(AgentRevision.Key key);
}
