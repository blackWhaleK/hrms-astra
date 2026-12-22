package com.company.hrms.astra.server.runtime;

import com.company.hrms.astra.hr.revision.HrExtensionCatalog;
import com.company.hrms.astra.mcp.AstraMcpHandler;
import com.company.hrms.astra.mcp.McpApprovalStatus;
import com.company.hrms.astra.mcp.McpCaller;
import com.company.hrms.astra.mcp.McpTools;
import com.company.hrms.astra.server.identity.RlzyIdentityFilter;
import com.company.hrms.astra.store.db.DbEventStore;
import com.company.hrms.astra.store.db.DbExtensionCatalog;
import com.company.hrms.astra.store.db.DbMcpCatalog;
import com.company.hrms.astra.store.db.mapper.McpMapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.function.RouterFunction;
import org.springframework.web.servlet.function.ServerResponse;

/** 将过滤器已认证的身份绑定到单次 SDK 请求。路由与过滤器共用同一端点配置。 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = {"astra.mcp.enabled", "spring.ai.mcp.server.enabled"}, havingValue = "true")
class McpConfiguration {
    @Bean
    McpTools.ApprovalPorts approvalPorts(McpSessionStarter starter, DbEventStore ledger, McpMapper mapper) {
        return new McpTools.ApprovalPorts(starter, new McpApprovalStatus(ledger, mapper));
    }

    @Bean
    McpTools mcpTools(DbMcpCatalog catalog, HrExtensionCatalog extensions, McpMapper mapper,
                      DbExtensionCatalog store, McpTools.ApprovalPorts approvals) {
        return new McpTools(catalog, extensions, mapper, store, approvals);
    }

    @Bean
    RouterFunction<ServerResponse> mcpRoutes(McpTools tools, ObjectMapper json,
            @Value("${astra.mcp.endpoint}") String endpoint,
            @Value("${spring.ai.mcp.server.name}") String name,
            @Value("${spring.ai.mcp.server.version}") String version) {
        var handler = new AstraMcpHandler(name, version, json, tools);
        return handler.routes(endpoint, request -> {
            var servlet = request.servletRequest();
            var identity = RlzyIdentityFilter.requireIdentity(servlet);
            String traceId = (String) servlet.getAttribute(RlzyIdentityFilter.TRACE_ID);
            return new McpCaller(request.pathVariable("agentId"), identity.actor(), identity.scope(), traceId);
        });
    }
}
