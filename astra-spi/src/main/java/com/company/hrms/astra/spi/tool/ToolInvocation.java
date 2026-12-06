package com.company.hrms.astra.spi.tool;

import com.company.hrms.astra.protocol.Actor;
import com.company.hrms.astra.spi.SpiChecks;
import com.fasterxml.jackson.databind.JsonNode;

/** 工具执行参数快照。存在外部副作用时，effectId 由运行时生成并在重试时复用。 */
public record ToolInvocation(String sessionKey, Actor actor, String toolUseId, JsonNode arguments, String effectId) {

    public ToolInvocation {
        SpiChecks.text(sessionKey, "sessionKey");
        SpiChecks.require(actor != null, "actor");
        SpiChecks.text(toolUseId, "toolUseId");
        arguments = SpiChecks.jsonObject(arguments, "arguments");
        if (effectId != null) {
            SpiChecks.text(effectId, "effectId");
        }
    }

    @Override
    public JsonNode arguments() {
        return arguments.deepCopy();
    }
}
