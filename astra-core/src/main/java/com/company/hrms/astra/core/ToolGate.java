package com.company.hrms.astra.core;

import com.company.hrms.astra.protocol.Actor;
import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.protocol.ErrorCode;
import com.company.hrms.astra.protocol.JcsCanonicalizer;
import com.company.hrms.astra.protocol.Sha256;
import com.company.hrms.astra.spi.hrms.HrmsGateway.WriteOperation;
import com.company.hrms.astra.spi.model.ModelToolCall;
import com.company.hrms.astra.spi.scope.DataScope;
import com.company.hrms.astra.spi.tool.ToolDef;
import com.company.hrms.astra.spi.tool.ToolSchema;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.networknt.schema.JsonSchemaException;
import com.networknt.schema.JsonSchemaFactory;
import com.networknt.schema.SpecVersion;

import java.util.Map;
import java.util.Set;

/** 使用当前回合锁定的元数据，在产生任何副作用前校验工具调用。 */
public final class ToolGate {
    private static final String TARGET = "target_rlzy_id";
    private static final JsonSchemaFactory SCHEMAS = JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V202012);
    private static final Set<String> DIALECTS = Set.of("https://json-schema.org/draft/2020-12/schema",
            "https://json-schema.org/draft/2019-09/schema", "http://json-schema.org/draft-07/schema#",
            "http://json-schema.org/draft-06/schema#", "http://json-schema.org/draft-04/schema#");

    ToolExecution check(SessionJournal.Batch batch, Input input) {
        var call = input.call();
        var binding = input.revision().catalog().tools().stream()
                .filter(tool -> tool.definition().name().equals(call.name())).findFirst()
                .orElseThrow(() -> new AstraException(ErrorCode.E_FORBIDDEN, "工具不可用"));
        ToolDef tool = binding.definition();
        if (!visible(tool, input.actor()) || ArgumentRecovery.disabled(batch.state(), tool)) {
            throw new AstraException(ErrorCode.E_FORBIDDEN, "工具对当前身份或回合不可用");
        }
        ObjectNode args = validate(batch, tool, call.rawArguments());
        String target = requireScope(binding, input.actor(), input.scope(), args);
        var execution = execution(binding, call, args, target);
        if (tool.meta().outward() && UncertainEffectFence.blocked(batch.state(), execution)) {
            throw new AstraException(ErrorCode.E_VERIFICATION_REQUIRED, "上一笔相同申请结果未确认，请先核验");
        }
        return execution;
    }

    /** 在创建账本前和实际执行前使用相同的目标校验，防止新入口漏掉部门与薪酬限制。 */
    public static String requireScope(AgentRevision.Tool binding, Actor actor, DataScope scope, ObjectNode args) {
        var tool = binding.definition();
        String target = args.has(TARGET) ? args.path(TARGET).textValue() : actor.rlzyId();
        var operation = binding.operation();
        boolean allowed = operation == null ? scope.allowsTarget(target)
                : operation.allows(scope, target, args);
        if (!allowed || (tool.meta().sensitivity() == com.company.hrms.astra.spi.tool.Sensitivity.L4
                && !actor.rlzyId().equals(target))) {
            throw new AstraException(ErrorCode.E_DATA_SCOPE, "目标员工超出管辖范围");
        }
        if (operation == null && args.has(WriteOperation.TARGET_DEPT_ID)
                && !scope.allowsDepartment(args.path(WriteOperation.TARGET_DEPT_ID).textValue())) {
            throw new AstraException(ErrorCode.E_DATA_SCOPE, "目标部门超出管辖范围");
        }
        return target;
    }

    static ToolExecution restore(Actor actor, AgentRevision revision, ModelToolCall call) {
        var binding = revision.catalog().tools().stream().filter(tool -> tool.definition().name().equals(call.name()))
                .findFirst().orElseThrow(() -> new AstraException(ErrorCode.E_SEAM_MISSING, "意图对应的工具版本缺失"));
        var args = validate(binding.definition().schema(), call.rawArguments());
        return execution(binding, call, args, args.has(TARGET) ? args.path(TARGET).textValue() : actor.rlzyId());
    }

    private static ToolExecution execution(AgentRevision.Tool binding, ModelToolCall call, ObjectNode args, String target) {
        // 显式本人与省略目标具有相同业务语义，生成同一个围栏键。
        String hash = argumentsHash(args, target);
        return new ToolExecution(binding, call.toolUseId(), args, new ToolExecution.Target(target, hash));
    }

    private static String argumentsHash(ObjectNode args, String target) {
        return Sha256.hex(JcsCanonicalizer.canonicalize(args.deepCopy().put(TARGET, target)));
    }

    /** 新会话预检与单会话执行必须使用同一规范化键，避免更换会话绕过未知结果保护。 */
    public static String fenceKey(String name, ObjectNode args, String target) {
        return UncertainEffectFence.key(name, argumentsHash(args, target));
    }

    public static boolean visible(ToolDef tool, Actor actor) {
        var roles = tool.meta().requiredRoles();
        return roles.isEmpty() || actor.roles().stream().anyMatch(roles::contains);
    }

    public static ObjectNode validate(ToolSchema schema, String raw) {
        try {
            // 原始模型参数中的小数在进入精确计算与筛选前不得先经 binary64 舍入。
            var parsed = CoreJson.JSON.reader().with(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
                    .readTree(raw);
            if (!(parsed instanceof ObjectNode arguments)) {
                throw invalid();
            }
            var failures = compiledSchema(schema).validate(arguments);
            if (!failures.isEmpty()) {
                var paths = failures.stream().map(error -> error.getInstanceLocation().toString()).distinct().sorted().toList();
                throw new AstraException(ErrorCode.E_RELATION, "工具参数未通过 Schema 校验", Map.of("paths", paths));
            }
            return arguments;
        } catch (JsonProcessingException | JsonSchemaException cause) {
            throw new AstraException(ErrorCode.E_RELATION, "工具参数或 Schema 格式无效", Map.of(), cause);
        }
    }

    public static void validateSchema(ToolSchema tool) {
        try {
            compiledSchema(tool).initializeValidators();
        } catch (JsonSchemaException cause) {
            throw new AstraException(ErrorCode.E_RELATION, "工具 Schema 格式无效", Map.of(), cause);
        }
    }

    private static com.networknt.schema.JsonSchema compiledSchema(ToolSchema tool) {
        var definition = tool.inputSchema();
        checkLocalReferences(definition);
        return SCHEMAS.getSchema(definition);
    }

    private static ObjectNode validate(SessionJournal.Batch batch, ToolDef tool, String raw) {
        try {
            var args = validate(tool.schema(), raw);
            ArgumentRecovery.observe(batch, tool, true);
            return args;
        } catch (AstraException rejected) {
            ArgumentRecovery.observe(batch, tool, false);
            throw rejected;
        }
    }

    private static void checkLocalReferences(JsonNode node) {
        if (node.isObject()) {
            if (node.has("$schema") && !DIALECTS.contains(node.path("$schema").asText())) {
                throw invalid();
            }
            for (String key : Set.of("$ref", "$dynamicRef", "$recursiveRef")) {
                if (node.has(key) && !node.path(key).asText().startsWith("#")) {
                    throw invalid();
                }
            }
        }
        if (node.isContainerNode()) {
            node.forEach(ToolGate::checkLocalReferences);
        }
    }

    private static AstraException invalid() {
        return new AstraException(ErrorCode.E_RELATION, "工具参数必须为 JSON 对象，Schema 引用必须为本地引用");
    }

    record Input(Actor actor, DataScope scope, AgentRevision revision, ModelToolCall call) {
    }
}
