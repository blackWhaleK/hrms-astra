package com.company.hrms.astra.spi.tool;

import com.company.hrms.astra.spi.SpiChecks;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 合并后的工具定义集合，注册时校验跨插件的只读核验关系。 */
public final class ToolCatalog {

    private final Map<String, ToolDef> tools;

    public ToolCatalog(List<ToolDef> definitions) {
        Map<String, ToolDef> byName = new LinkedHashMap<>();
        for (ToolDef definition : SpiChecks.list(definitions, "tools")) {
            SpiChecks.require(byName.putIfAbsent(definition.name(), definition) == null, "tools.name");
        }
        byName.values().forEach(tool -> validateVerifiers(tool, byName));
        tools = Collections.unmodifiableMap(byName);
    }

    public Map<String, ToolDef> tools() {
        return tools;
    }

    private static void validateVerifiers(ToolDef tool, Map<String, ToolDef> byName) {
        for (String name : tool.meta().verifiesTools()) {
            ToolDef verifier = byName.get(name);
            // 只有只读工具可以充当未知写操作的核验入口。
            SpiChecks.require(verifier != null && verifier.meta().effectKind() == ToolMeta.EffectKind.NONE, "verifiesTools");
        }
    }
}
