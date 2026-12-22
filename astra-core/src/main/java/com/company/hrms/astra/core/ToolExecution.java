package com.company.hrms.astra.core;

import com.company.hrms.astra.spi.tool.ToolMeta.EffectKind;
import com.fasterxml.jackson.databind.node.ObjectNode;

/** 已通过执行门卫的工具参数，按业务目标与规范化参数建立幂等围栏。 */
record ToolExecution(AgentRevision.Tool tool, String toolUseId, ObjectNode arguments, Target target) {
    ToolExecution {
        arguments = arguments.deepCopy();
    }

    @Override
    public ObjectNode arguments() {
        return arguments.deepCopy();
    }

    boolean local() {
        return tool.definition().meta().effectKind() == EffectKind.LOCAL;
    }

    String name() {
        return tool.definition().name();
    }

    record Target(String rlzyId, String argsHash) {
    }
}
