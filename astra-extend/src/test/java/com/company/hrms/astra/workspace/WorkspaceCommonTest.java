package com.company.hrms.astra.workspace;

import com.company.hrms.astra.core.ToolGate;
import com.company.hrms.astra.protocol.*;
import com.company.hrms.astra.spi.plugin.PluginDefinition;
import com.company.hrms.astra.spi.tool.*;
import com.company.hrms.astra.workspace.plugin.WorkspaceCommonPlugin;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.json.JsonMapper;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.*;

class WorkspaceCommonTest {
    private final JsonMapper json = new JsonMapper();
    private final Map<String, ToolDef> tools = new ToolCatalog(PluginDefinition.from(new WorkspaceCommonPlugin()).tools()).tools();

    @Test
    void calculatesDecimalPowersAndDatesWithExplicitRounding() throws Exception {
        assertThat(run("calc_eval","""
                {"values":[10000000000000000.125,-10000000000000000],"scale":3}
                """).path("result").asText()).isEqualTo("0.125");
        assertThat(calc("0.1 + 0.2")).isEqualTo("0.3000");
        assertThat(calc("ROUND(1.005,2) + ABS(-3) * MAX(1,2) - MIN(4,5) % 3")).isEqualTo("6.0100");
        assertThat(calc("2^3^2 - (2+3)*2 + 2^-1")).isEqualTo("502.5000");
        assertThat(calc("1/32 + AVG(0,0.2)")).isEqualTo("0.1313");
        assertThat(run("calc_eval","""
                {"expression":"SUM(values)","values":[1.1,2.2],"scale":1}
                """).get("result").asText()).isEqualTo("3.3");
        assertThat(run("calc_eval","""
                {"dateOp":{"kind":"add_days","startDate":"2024-02-28","days":1}}
                """).get("result").asText()).isEqualTo("2024-02-29");
        assertThat(run("calc_eval","""
                {"dateOp":{"kind":"workdays_approx","startDate":"2026-12-18","endDate":"2026-12-22"}}
                """).get("result").asInt()).isEqualTo(2);
        for (String expr : List.of("1/0","1+","2^99999","T(java.lang.Runtime)","(".repeat(100) + "1" + ")".repeat(100))) {
            assertThatThrownBy(() -> calc(expr)).isInstanceOf(AstraException.class);
        }
    }

    @Test
    void validatesPlanAndInteractiveSchema() throws Exception {
        assertThat(tools).hasSize(4);
        assertThat(tools.get("ask_user_question").meta().effectKind()).isEqualTo(ToolMeta.EffectKind.INTERACTIVE);
        assertThatThrownBy(() -> run("ask_user_question","""
                {"questions":[{"id":"x","question":"选择","options":["唯一"]}]}
                """)).isInstanceOf(AstraException.class);
        assertThatThrownBy(() -> run("todo_write","""
                {"todos":[{"id":"a","title":"步骤","status":"pending"},{"id":"a","title":"重复","status":"completed"}]}
                """)).isInstanceOf(AstraException.class);
        assertThat(run("todo_write","""
                {"todos":[{"id":"a","title":"步骤","status":"completed"}]}
                """).path("todos")).hasSize(1);
    }

    @Test
    void validatesAllViewsAndBlocksHtmlLinksAndUnknownOptions() throws Exception {
        view("chart", """
                {"type":"line","categories":["一"],"series":[{"name":"收入","data":[1]}]}""");
        view("table", """
                {"columns":["列"],"rows":[["值"]]}""");
        view("metrics", """
                {"items":[{"label":"A","value":3},{"label":"B","value":4}]}""");
        String raw = """
                {"tooltip":{},"series":[{"type":"scatter","name":"数据","data":[[1,2]]}]}""";
        assertThat(view("raw_echarts", raw).at("/spec/tooltip/renderMode").asText()).isEqualTo("richText");
        for (var invalid : List.of("<img onerror=x>", "image://https://example.com/a", "function(){}", "javascript:x")) {
            assertThatThrownBy(() -> view("raw_echarts", raw.replace("数据", invalid))).isInstanceOf(AstraException.class);
        }
        assertThatThrownBy(() -> view("raw_echarts", raw.replace("tooltip","toolbox"))).isInstanceOf(AstraException.class);
        for (var mode : List.of("chart","metrics","table","raw_echarts")) {
            assertThatThrownBy(() -> view(mode, "{}")).isInstanceOf(AstraException.class);
        }
    }

    @Test
    void allowsComparisonsAndKeepsChartResourcesInert() throws Exception {
        view("table", """
                {"columns":["a<b"],"rows":[["x => y"],["同比 > 10%"]]}""");
        view("metrics", """
                {"items":[{"label":"a<b","value":"x => y"},{"label":">5年","value":"<3年"}]}""");
        var chart = """
                {"type":"bar","categories":["<3年",">5年"],"series":[{"name":"同比 > 10%","data":[1,2]}]}""";
        var raw = """
                {"series":[{"type":"bar","name":"<3年","data":[1,2]}]}""";
        view("chart", chart);
        view("raw_echarts", raw);
        for (var invalid : List.of("IMAGE:", "Http:", "https:", "javascript :", "data:", "file:", "blob:",
                "//", "url (", "function(", "x => x", "<B>", "</a>", "<!--")) {
            assertThatThrownBy(() -> view("chart", chart.replace("<3年", invalid))).isInstanceOf(AstraException.class);
            assertThatThrownBy(() -> view("raw_echarts", raw.replace("<3年", invalid))).isInstanceOf(AstraException.class);
        }
    }

    private JsonNode view(String mode, String spec) throws Exception {
        return run("ui_render", "{\"viewType\":\"" + mode + "\",\"title\":\"标题\",\"spec\":" + spec + "}");
    }

    private String calc(String expr) throws Exception {
        return run("calc_eval", json.createObjectNode().put("expression",expr).toString()).path("result").asText();
    }

    private JsonNode run(String name, String raw) throws Exception {
        var def = tools.get(name);
        var actor = new Actor("RL01", "员工", null, null, List.of());
        var args = ToolGate.validate(def.schema(), raw);
        var result = def.handler().execute(new ToolInvocation("session",actor,"use",args,null));
        assertThat(result.uiDetails()).isNull();
        return json.reader().with(com.fasterxml.jackson.databind.DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
                .without(com.fasterxml.jackson.databind.cfg.JsonNodeFeature.STRIP_TRAILING_BIGDECIMAL_ZEROES)
                .readTree(result.summaryText());
    }
}
