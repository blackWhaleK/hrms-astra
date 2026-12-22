package com.company.hrms.astra.mcp;

import com.company.hrms.astra.ledger.DecisionSnapshot;
import com.company.hrms.astra.spi.model.ModelToolCall;
import com.fasterxml.jackson.databind.JsonNode;

/** 同步挂起端口。沿用调用方的普通事务，使首次审批与调用审计同时提交，无需持有审批配置锁。 */
@FunctionalInterface
public interface McpWritePort {
    DecisionSnapshot.Request park(McpCaller caller, ModelToolCall proposal, int agentRevision, JsonNode toolSnapshot);
}
