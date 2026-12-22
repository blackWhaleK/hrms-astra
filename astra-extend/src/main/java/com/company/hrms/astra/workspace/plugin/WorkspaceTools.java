package com.company.hrms.astra.workspace.plugin;

import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.protocol.ErrorCode;
import com.company.hrms.astra.protocol.Trust;
import com.company.hrms.astra.spi.tool.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.util.Map;
import java.util.Set;

/** 统一冻结工作区工具契约。错误只携带固定文本，原始文件及第三方异常不进入工具摘要。 */
final class WorkspaceTools {
    static final JsonMapper JSON = new JsonMapper();
    private static final JsonNode SCHEMAS = load();

    private WorkspaceTools() {}

    private static JsonNode load() {
        try (var in = WorkspaceTools.class.getResourceAsStream("/workspace/tools.json")) {
            return JSON.readTree(in);
        } catch (IOException cause) {
            throw new IllegalStateException("工作区工具契约加载失败", cause);
        }
    }

    static ToolDef definition(String name, String description, ToolMeta.EffectKind kind, Handler handler) {
        var schema = new ToolSchema(name, description, SCHEMAS.get(name));
        boolean local = kind == ToolMeta.EffectKind.LOCAL;
        var meta = new ToolMeta(!local, "file_delete".equals(name), false,
                local ? ReplayPolicy.IDEMPOTENT : ReplayPolicy.SAFE, Sensitivity.L2, Set.of(), Set.of(),
                DeferLoading.AUTO, ToolMeta.DEFAULT_INVALID_ARGUMENT_LIMIT, kind);
        return new ToolDef(schema, meta, invocation -> {
            try {
                var result = handler.run(invocation);
                return new ToolResult(result.toString(), Trust.UNTRUSTED, null);
            } catch (AstraException known) {
                throw known;
            } catch (IOException | RuntimeException cause) {
                throw new AstraException(ErrorCode.E_RELATION, "工具输入或文件格式无效", Map.of(), cause);
            }
        });
    }

    @FunctionalInterface
    interface Handler {
        JsonNode run(ToolInvocation invocation) throws IOException;
    }
}
