package com.company.hrms.astra.spi.tool;

import com.company.hrms.astra.spi.SpiChecks;

/** 可注册的代码工具。运行时只向模型公开 schema，并在通过门卫后使用 handler。 */
public record ToolDef(ToolSchema schema, ToolMeta meta, ToolHandler handler) {

    public ToolDef {
        SpiChecks.require(schema != null, "schema");
        SpiChecks.require(meta != null, "meta");
        SpiChecks.require(handler != null, "handler");
        SpiChecks.require(!meta.verifiesTools().contains(schema.name()), "verifiesTools");
        if (meta.sensitivity() == Sensitivity.L4) {
            handler = confidentialHandler(handler);
        }
    }

    public String name() {
        return schema.name();
    }

    private static ToolHandler confidentialHandler(ToolHandler handler) {
        return invocation -> {
            ToolResult result = handler.execute(invocation);
            // 机密工具的模型摘要只能使用固定文本，真实明细由授权流程展示。
            SpiChecks.require(result != null && result.isConfidential(), "result");
            return result;
        };
    }
}
