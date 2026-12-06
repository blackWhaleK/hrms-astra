package com.company.hrms.astra.spi.tool;

/** 风险校验、审批及副作用意图落账后，由运行时调用的业务入口。 */
@FunctionalInterface
public interface ToolHandler {

    ToolResult execute(ToolInvocation invocation);
}
