package com.company.hrms.astra.core;

import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.protocol.ErrorCode;
import com.company.hrms.astra.spi.model.ModelToolCall;
import com.company.hrms.astra.spi.tool.ToolSchema;

final class Disclosure {
    static final String TOOL_DESCRIBE = "tool_describe";
    static final String SKILL_LOAD = "skill_load";
    static final ToolSchema TOOL_SCHEMA = schema(TOOL_DESCRIBE, "披露指定工具的参数 Schema", "name");
    static final ToolSchema SKILL_SCHEMA = schema(SKILL_LOAD, "加载指定技能", "skillId");

    private Disclosure() {
    }

    static boolean builtIn(String name) {
        return TOOL_DESCRIBE.equals(name) || SKILL_LOAD.equals(name);
    }

    static Result execute(ModelToolCall call, PromptComposer.Plan plan) {
        if (TOOL_DESCRIBE.equals(call.name())) {
            String name = ToolGate.validate(TOOL_SCHEMA, call.rawArguments()).path("name").asText();
            var schema = plan.deferredTools().get(name);
            if (schema == null) {
                throw new AstraException(ErrorCode.E_FORBIDDEN, "工具不在可披露范围");
            }
            return new Result("工具已披露，将在下一步提供参数 Schema。", "disclosedToolName", schema.name());
        }
        String id = ToolGate.validate(SKILL_SCHEMA, call.rawArguments()).path("skillId").asText();
        if (!plan.onDemandSkills().containsKey(id)) {
            throw new AstraException(ErrorCode.E_FORBIDDEN, "技能不在可加载范围");
        }
        return new Result("技能已加载，将在下一步提供正文。", "loadedSkillId", id);
    }

    private static ToolSchema schema(String name, String description, String argument) {
        var schema = CoreJson.object().put("type", "object").put("additionalProperties", false);
        schema.putArray("required").add(argument);
        schema.putObject("properties").putObject(argument).put("type", "string").put("minLength", 1);
        return new ToolSchema(name, description, schema);
    }

    record Result(String summary, String field, String value) {
    }
}
