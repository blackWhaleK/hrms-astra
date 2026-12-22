package com.company.hrms.astra.workspace.plugin;

import com.company.hrms.astra.core.ToolOutputGuard;
import com.company.hrms.astra.protocol.Trust;
import com.company.hrms.astra.spi.SpiChecks;
import com.company.hrms.astra.spi.plugin.AstraPlugin;
import com.company.hrms.astra.spi.tool.ToolDef;
import com.company.hrms.astra.workspace.calc.Calculator;
import com.company.hrms.astra.workspace.ui.ViewValidator;
import com.fasterxml.jackson.databind.JsonNode;

import java.util.HashSet;
import java.util.List;

import static com.company.hrms.astra.spi.tool.ToolMeta.EffectKind.*;
import static com.company.hrms.astra.workspace.plugin.WorkspaceTools.definition;

/** 与文件沙箱独立的无状态插件，可由任意场景单独挂载。 */
public final class WorkspaceCommonPlugin implements AstraPlugin {
    private final Calculator calculator = new Calculator();
    private final ViewValidator validator = new ViewValidator();
    private final List<ToolDef> tools = List.of(
            definition("todo_write", "提交完整任务清单，按相同 id 更新步骤状态", NONE,
                    i -> snapshot("todo_write", i.arguments(), "todos")),
            definition("calc_eval", "十进制算术 + - * / % ^ 和 ROUND、ABS、MIN、MAX、SUM、AVG，可用 SUM(values)。"
                    + "日期差与近似工作日含起日不含止日", NONE, i -> calculator.evaluate(i.arguments())),
            definition("ask_user_question", "向本人询问 1 至 4 个单选或多选问题并等待回答", INTERACTIVE,
                    i -> snapshot("ask_user_question", i.arguments(), "questions")),
            definition("ui_render", "展示声明式视图。chart 使用 type、categories、series[{name,data}]；"
                    + "metrics 使用 items[{label,value,unit}]；table 使用 columns、rows；raw_echarts 使用安全 option",
                    NONE, i -> snapshot("ui_render", validator.validate(i.arguments()), null)));

    private static JsonNode snapshot(String name, JsonNode args, String key) {
        if (key != null) {
            var ids = new HashSet<String>();
            for (var item : args.path(key)) {
                if ("todos".equals(key)) {
                    SpiChecks.text(item.path("title").textValue(), "title");
                }
                SpiChecks.require(ids.add(item.path("id").asText()) && !item.path("id").asText().isBlank(), "id");
            }
        }
        // 卡片必须能完整往返模型输出守卫，禁止将截断后的 JSON 当成成功快照。
        String guarded = ToolOutputGuard.render(name, args.toString(), Trust.UNTRUSTED, null);
        SpiChecks.require(!guarded.contains("…[truncated]"), "snapshot.size");
        return args;
    }

    @Override public String pluginId() { return "workspace.common"; }
    @Override public String version() { return "1.0.0"; }
    @Override public String name() { return "通用工具"; }
    @Override public String description() { return "任务清单、精确计算、本人澄清与声明式视图"; }
    @Override public List<ToolDef> tools() { return tools; }
}
