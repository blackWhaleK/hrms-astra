package com.company.hrms.astra.workspace.ui;

import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.protocol.ErrorCode;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.HashSet;
import java.util.Set;
import java.util.regex.Pattern;

/** 声明式视图的无状态边界。只返回经过结构和资源检查的快照，图表不接受脚本或 HTML。 */
public final class ViewValidator {
    private static final int MAX_DEPTH = 12;
    private static final int MAX_ROWS = 500;
    private static final int MAX_SERIES = 20;
    private static final Set<String> CHARTS = Set.of("bar","stacked_bar","horizontal_bar","line","area",
            "pie","donut","radar","dual_axis","combo");
    private static final Set<String> SERIES = Set.of("line","bar","pie","radar","scatter","effectScatter",
            "funnel","heatmap","gauge","boxplot","candlestick","treemap","sunburst");
    private static final Set<String> ROOT = Set.of("title","legend","grid","tooltip","xAxis","yAxis","radar",
            "series","color","visualMap","backgroundColor","animation","polar","radiusAxis","angleAxis");
    private static final Set<String> OPTIONS = Set.of("name","type","text","subtext","left","top","right","bottom",
            "width","height","data","value","show","color","backgroundColor","borderColor","borderWidth",
            "borderRadius","opacity","fontSize","fontWeight","textStyle","itemStyle","lineStyle","areaStyle",
            "radius","center","label","labelLine","position","distance","rotate","axisLabel","axisLine","axisTick",
            "splitLine","splitNumber","interval","min","max","orient","stack","smooth","symbolSize","barWidth",
            "trigger","containLabel","inverse","boundaryGap","xAxisIndex","yAxisIndex","indicator","shape",
            "inRange","calculable","pieces","dimension","range","categories","sort","gap","minSize","maxSize",
            "emphasis","focus","scale","startAngle","endAngle","children","silent","selectedMode","coordinateSystem",
            "renderMode","confine");
    private static final Pattern UNSAFE = Pattern.compile(
            "(?i)<[a-z!/]|\\\\|(?:https?|image|javascript|data|file|ftp|blob)\\s*:|//|function\\s*\\(|=>|url\\s*\\(");

    public ObjectNode validate(JsonNode input) {
        require(input.isObject() && text(input.path("title")) && input.path("spec").isObject());
        var view = (ObjectNode) input.deepCopy();
        // 指标和表格仅作文本插值，图表还会进入 ECharts 配置解释器。
        var type = view.path("viewType").asText();
        checkStrings(view, 0, "chart".equals(type) || "raw_echarts".equals(type));
        var spec = (ObjectNode) view.get("spec");
        switch (type) {
            case "chart" -> chart(spec);
            case "metrics" -> metrics(spec);
            case "table" -> table(spec);
            case "raw_echarts" -> {
                if (spec.has("option")) {
                    require(spec.size() == 1 && spec.get("option").isObject());
                    spec = (ObjectNode) spec.get("option");
                }
                rawOptions(spec, true);
                var series = spec.path("series");
                array(series, 1, MAX_SERIES);
                for (var item : series) {
                    require(SERIES.contains(item.path("type").asText()));
                    array(item.path("data"), 1, MAX_ROWS);
                }
            }
            default -> throw invalid();
        }
        return view;
    }

    private static void checkStrings(JsonNode node, int depth, boolean chart) {
        require(depth <= MAX_DEPTH);
        if (chart && node.isTextual()) {
            require(!UNSAFE.matcher(node.textValue()).find());
        }
        node.forEach(child -> checkStrings(child, depth + 1, chart));
    }

    private static void rawOptions(JsonNode node, boolean root) {
        if (node.isArray()) {
            node.forEach(child -> rawOptions(child, false));
            return;
        }
        if (!node.isObject()) {
            return;
        }
        node.properties().forEach(field -> {
            String key = field.getKey();
            require((root ? ROOT : OPTIONS).contains(key));
            rawOptions(field.getValue(), false);
        });
        // 富文本模式由画布绘制，禁用 HTML tooltip 及自定义 formatter。
        if (node.has("tooltip")) {
            require(node.get("tooltip").isObject());
            ((ObjectNode) node.get("tooltip")).put("renderMode", "richText").put("confine", true);
        }
    }

    private static void chart(JsonNode spec) {
        require(CHARTS.contains(spec.path("type").asText()));
        var categories = spec.path("categories");
        array(categories, 1, MAX_ROWS);
        categories.forEach(v -> require(text(v)));
        var series = spec.path("series");
        array(series, 1, MAX_SERIES);
        for (var item : series) {
            require(text(item.path("name")));
            var data = item.path("data");
            require(data.isArray() && data.size() == categories.size());
            data.forEach(value -> require(value.isNumber() || value.isNull()));
            require(!item.has("type") || Set.of("bar", "line").contains(item.path("type").asText()));
            require(!item.has("yAxisIndex") || item.get("yAxisIndex").isInt()
                    && Set.of(0, 1).contains(item.get("yAxisIndex").asInt()));
        }
    }

    private static void metrics(JsonNode spec) {
        var items = spec.path("items");
        array(items, 2, 6);
        for (var item : items) {
            require(text(item.path("label")) && (text(item.path("value")) || item.path("value").isNumber()));
            require(!item.has("unit") || item.get("unit").isTextual());
        }
    }

    private static void table(JsonNode spec) {
        var names = new HashSet<String>();
        var columns = spec.path("columns");
        array(columns, 1, 100);
        for (var column : columns) {
            var key = column.isTextual() ? column : column.path("key");
            require(text(key) && names.add(key.asText()) && !Set.of("__proto__", "constructor", "prototype").contains(key.asText()));
        }
        var rows = spec.path("rows");
        array(rows, 0, MAX_ROWS);
        for (var row : rows) {
            require(row.isArray() || row.isObject());
            require(row.size() == names.size());
            row.fieldNames().forEachRemaining(name -> require(names.contains(name)));
            row.forEach(cell -> require(cell.isValueNode()));
        }
    }

    private static boolean text(JsonNode node) {
        return node.isTextual() && !node.asText().isBlank();
    }

    private static void array(JsonNode value, int min, int max) {
        require(value.isArray() && value.size() >= min && value.size() <= max);
    }

    private static void require(boolean valid) {
        if (!valid) {
            throw invalid();
        }
    }

    private static AstraException invalid() {
        return new AstraException(ErrorCode.E_RELATION, "视图结构或资源不在允许范围内");
    }
}
