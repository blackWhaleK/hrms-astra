package com.company.hrms.astra.mcp;

import com.company.hrms.astra.store.db.DbMcpCatalog;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.json.McpJsonMapper;
import io.modelcontextprotocol.server.McpStatelessServerHandler;
import io.modelcontextprotocol.server.transport.WebMvcStatelessServerTransport;
import io.modelcontextprotocol.spec.McpSchema.JSONRPCResponse.JSONRPCError;
import io.modelcontextprotocol.spec.ProtocolVersions;
import org.springframework.web.servlet.function.RouterFunction;
import org.springframework.web.servlet.function.ServerRequest;
import org.springframework.web.servlet.function.ServerResponse;
import reactor.core.publisher.Mono;

import java.util.Map;
import java.util.function.Function;

import static io.modelcontextprotocol.spec.McpSchema.*;

/** 官方无状态传输的动态请求处理器。实例可共享，绝不在初始化阶段缓存某个用户的工具表。 */
public final class AstraMcpHandler implements McpStatelessServerHandler {
    private static final int METHOD_NOT_FOUND = -32601;
    private static final int INVALID_REQUEST = -32600;
    private static final int INTERNAL_ERROR = -32603;
    private final Implementation server;
    private final ObjectMapper json;
    private final McpTools tools;

    public AstraMcpHandler(String name, String version, ObjectMapper json, McpTools tools) {
        this.server = new Implementation(name, version);
        this.json = json;
        this.tools = tools;
    }

    public RouterFunction<ServerResponse> routes(String endpoint, Function<ServerRequest, McpCaller> identity) {
        var transport = WebMvcStatelessServerTransport.builder().jsonMapper(McpJsonMapper.getDefault())
                .messageEndpoint(DbMcpCatalog.requireEndpoint(endpoint) + "/{agentId}")
                .contextExtractor(request -> identity.apply(request).context()).build();
        transport.setMcpHandler(this);
        // 在 SDK 解析正文或生成调用审计之前排除未知路径。
        return transport.getRouterFunction().filter((request, next) -> {
            if (!tools.sceneExists(request.pathVariable("agentId"))) {
                return ServerResponse.notFound().build();
            }
            return next.handle(request);
        });
    }

    @Override
    public Mono<JSONRPCResponse> handleRequest(McpTransportContext context, JSONRPCRequest request) {
        // 传输层会直接记录抛出的异常消息，边界上只交付固定错误，禁止带出参数或下游正文。
        return Mono.fromSupplier(() -> dispatch(McpCaller.from(context), request))
                .onErrorReturn(error(request, INTERNAL_ERROR, "服务暂不可用"));
    }

    private JSONRPCResponse dispatch(McpCaller caller, JSONRPCRequest request) {
        if (!JSONRPC_VERSION.equals(request.jsonrpc()) || request.method() == null || caller == null) {
            return error(request, INVALID_REQUEST, "无效请求");
        }
        JsonNode params = json.valueToTree(request.params());
        Object result = switch (request.method()) {
            case METHOD_INITIALIZE -> initialize(params.path("protocolVersion").asText());
            case METHOD_PING -> Map.of();
            case METHOD_TOOLS_LIST -> Map.of("tools", tools.list(caller));
            case METHOD_TOOLS_CALL -> tools.call(caller, params);
            default -> null;
        };
        if (result == null) {
            return error(request, METHOD_NOT_FOUND, "不支持的方法");
        }
        return new JSONRPCResponse(JSONRPC_VERSION, request.id(), result, null);
    }

    private InitializeResult initialize(String requested) {
        String version = ProtocolVersions.MCP_2025_03_26.equals(requested) ? requested : ProtocolVersions.MCP_2025_06_18;
        return new InitializeResult(version, ServerCapabilities.builder().tools(false).build(), server, null);
    }

    private static JSONRPCResponse error(JSONRPCRequest request, int code, String message) {
        return new JSONRPCResponse(JSONRPC_VERSION, request.id(), null, new JSONRPCError(code, message, null));
    }

    @Override
    public Mono<Void> handleNotification(McpTransportContext context, JSONRPCNotification notification) {
        // initialized 不产生会话，通知按协议只由传输层应答 202。
        return Mono.empty();
    }
}
