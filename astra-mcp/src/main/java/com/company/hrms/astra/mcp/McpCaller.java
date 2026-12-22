package com.company.hrms.astra.mcp;

import com.company.hrms.astra.protocol.Actor;
import com.company.hrms.astra.spi.scope.DataScope;
import io.modelcontextprotocol.common.McpTransportContext;

import java.util.Map;

/** 请求级身份快照，只由可信过滤器结果构造，异步切线程时随传输上下文传递。 */
public record McpCaller(String agentId, Actor actor, DataScope scope, String traceId) {
    private static final String KEY = McpCaller.class.getName();

    public McpTransportContext context() {
        return McpTransportContext.create(Map.of(KEY, this));
    }

    static McpCaller from(McpTransportContext context) {
        return (McpCaller) context.get(KEY);
    }
}
