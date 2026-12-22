package com.company.hrms.astra.workspace.format;

import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.protocol.ErrorCode;
import com.company.hrms.astra.workspace.effect.LocalEffectLedger;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.file.Path;
import java.util.*;
import java.util.regex.Pattern;

/** 无共享查询状态。逐行过滤，只保存分组累加器和有界 Top-N，不构造完整工作表。 */
public final class TableQueryEngine {
    private static final int MAX_ROWS = 100_000;
    private static final int MAX_LIMIT = 500;
    private static final int DEFAULT_LIMIT = 100;
    private static final int SCALE = 4;
    private static final JsonNodeFactory JSON = JsonNodeFactory.instance;
    private static final Pattern NUMBER = Pattern.compile("[+-]?(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)(?:[eE][+-]?[0-9]{1,3})?");

    public ObjectNode query(Path file, JsonNode args) throws IOException {
        var query = new Query(args);
        switch (LocalEffectLedger.extension(file)) {
            case "csv" -> CsvRows.scan(file, query::accept);
            case "xlsx" -> new XlsxDocumentCodec().scan(file, args.path("sheet").textValue(), query::accept);
            default -> throw invalid();
        }
        return query.finish();
    }

    private static final class Query {
        private final int header;
        private final int limit;
        private final Map<String, Integer> columns = new LinkedHashMap<>();
        private final List<String> keys = new ArrayList<>();
        private final List<Metric> metrics = new ArrayList<>();
        private final Map<List<String>, List<Aggregate>> groups = new LinkedHashMap<>();
        private final JsonNode filters;
        private final JsonNode order;
        private final PriorityQueue<Ranked> top;
        private final Comparator<Ranked> ranking;
        private int scanned;
        private int matched;
        private int sequence;

        Query(JsonNode args) {
            header = args.path("headerRow").asInt(1);
            limit = args.path("limit").asInt(DEFAULT_LIMIT);
            require(header >= 1 && header <= MAX_ROWS && limit >= 1 && limit <= MAX_LIMIT);
            filters = args.path("filters");
            order = args.path("orderBy");
            var names = new HashSet<String>();
            for (var key : args.path("groupBy")) {
                require(names.add(key.asText()));
                keys.add(key.asText());
            }
            for (var spec : args.path("metrics")) {
                var metric = new Metric(spec);
                require(names.add(metric.alias));
                metrics.add(metric);
            }
            ranking = this::compareRows;
            top = new PriorityQueue<>(ranking.reversed());
        }

        void accept(int number, ArrayNode row) {
            if (number < header) {
                return;
            }
            if (number == header) {
                readHeader(row);
                return;
            }
            scanned++;
            require(!columns.isEmpty() && scanned <= MAX_ROWS);
            for (var filter : filters) {
                if (!matches(value(row, filter.path("column").asText()), filter)) {
                    return;
                }
            }
            matched++;
            if (keys.isEmpty() && metrics.isEmpty()) {
                var result = JSON.objectNode();
                columns.forEach((name, index) -> result.put(name, value(row, name)));
                offer(result);
                return;
            }
            var tuple = keys.stream().map(key -> value(row, key)).toList();
            var aggregates = groups.computeIfAbsent(tuple, ignored -> metrics.stream().map(Aggregate::new).toList());
            for (var aggregate : aggregates) {
                var column = aggregate.metric.column;
                aggregate.add(column.isEmpty() ? "*" : value(row, column));
            }
        }

        private void readHeader(ArrayNode row) {
            for (int i = 0; i < row.size(); i++) {
                String name = row.get(i).asText("").strip();
                require(!name.isEmpty() && columns.putIfAbsent(name, i) == null);
            }
            require(columns.keySet().containsAll(keys));
            var resultNames = new HashSet<>(keys);
            for (var metric : metrics) {
                require(metric.column.isEmpty() || columns.containsKey(metric.column));
                resultNames.add(metric.alias);
            }
            for (var filter : filters) {
                require(columns.containsKey(filter.path("column").asText()));
                var op = filter.path("op").asText();
                require("is_empty".equals(op) || filter.hasNonNull("value"));
                require("in".equals(op) == filter.path("value").isArray());
            }
            for (var spec : order) {
                var available = resultNames.isEmpty() ? columns.keySet() : resultNames;
                require(available.contains(spec.path("column").asText()));
            }
        }

        private String value(ArrayNode row, String name) {
            var cell = row.path(columns.get(name));
            return cell.isObject() ? cell.path("value").asText("") : cell.asText("");
        }

        private int compareRows(Ranked a, Ranked b) {
            for (var sort : order) {
                String name = sort.get("column").asText();
                int cmp = compare(a.row.path(name).asText(""), b.row.path(name).asText(""));
                if (cmp != 0) {
                    return "DESC".equalsIgnoreCase(sort.path("direction").asText()) ? -cmp : cmp;
                }
            }
            return Integer.compare(a.index, b.index);
        }

        private void offer(ObjectNode row) {
            top.add(new Ranked(row, sequence++));
            if (top.size() > limit) {
                top.remove();
            }
        }

        ObjectNode finish() {
            require(!columns.isEmpty());
            if (groups.isEmpty() && keys.isEmpty() && !metrics.isEmpty()) {
                groups.put(List.of(), metrics.stream().map(Aggregate::new).toList());
            }
            groups.forEach((tuple, aggregates) -> {
                var row = JSON.objectNode();
                for (int i = 0; i < tuple.size(); i++) {
                    row.put(keys.get(i), tuple.get(i));
                }
                aggregates.forEach(a -> row.set(a.metric.alias, a.result()));
                offer(row);
            });
            var result = JSON.objectNode().put("scannedRows", scanned).put("matchedRows", matched);
            var rows = result.putArray("rows");
            top.stream().sorted(ranking).forEach(entry -> rows.add(entry.row));
            return result;
        }
    }

    private record Ranked(ObjectNode row, int index) {}

    private record Metric(String op, String column, String alias) {
        Metric(JsonNode spec) {
            this(spec.path("op").asText(), spec.path("column").asText(), spec.path("as").asText(
                    spec.path("op").asText() + (spec.has("column") ? "_" + spec.get("column").asText() : "")));
            require(!alias.isBlank() && ("COUNT".equals(op) || !column.isEmpty()));
        }
    }

    private static final class Aggregate {
        private final Metric metric;
        private Set<String> unique;
        private long count;
        private BigDecimal value;

        Aggregate(Metric metric) {
            this.metric = metric;
            if ("COUNT_DISTINCT".equals(metric.op)) {
                unique = new HashSet<>();
            }
        }

        void add(String text) {
            if (text.isBlank()) {
                return;
            }
            count++;
            switch (metric.op) {
                case "COUNT" -> { }
                case "COUNT_DISTINCT" -> unique.add(text);
                case "SUM", "AVG", "MIN", "MAX" -> {
                    var n = decimal(text);
                    value = switch (metric.op) {
                        case "MIN" -> value == null ? n : value.min(n);
                        case "MAX" -> value == null ? n : value.max(n);
                        default -> value == null ? n : value.add(n);
                    };
                }
                default -> throw invalid();
            }
        }

        JsonNode result() {
            return switch (metric.op) {
                case "COUNT" -> JSON.numberNode(count);
                case "COUNT_DISTINCT" -> JSON.numberNode(unique.size());
                case "AVG" -> count == 0 ? JSON.nullNode()
                        : JSON.numberNode(value.divide(BigDecimal.valueOf(count), SCALE, RoundingMode.HALF_UP));
                default -> value == null ? JSON.nullNode() : JSON.numberNode(value);
            };
        }
    }

    private static boolean matches(String value, JsonNode filter) {
        var target = filter.path("value");
        String text = target.asText();
        return switch (filter.path("op").asText()) {
            case "=" -> compare(value, text) == 0;
            case "!=" -> compare(value, text) != 0;
            case ">" -> !value.isBlank() && compare(value, text) > 0;
            case ">=" -> !value.isBlank() && compare(value, text) >= 0;
            case "<" -> !value.isBlank() && compare(value, text) < 0;
            case "<=" -> !value.isBlank() && compare(value, text) <= 0;
            case "contains" -> value.contains(text);
            case "is_empty" -> value.isBlank();
            case "in" -> {
                require(target.isArray());
                boolean found = false;
                for (var candidate : target) {
                    found |= compare(value, candidate.asText()) == 0;
                }
                yield found;
            }
            default -> throw invalid();
        };
    }

    private static int compare(String left, String right) {
        // 混合文本列先区分类型，保证 Top-N 的比较器具有传递性。
        boolean leftNumber = numeric(left);
        boolean rightNumber = numeric(right);
        if (leftNumber != rightNumber) {
            return leftNumber ? -1 : 1;
        }
        if (leftNumber) {
            return decimal(left).compareTo(decimal(right));
        }
        return left.compareTo(right);
    }

    private static boolean numeric(String value) {
        return value.length() <= 256 && NUMBER.matcher(value).matches();
    }

    private static BigDecimal decimal(String value) {
        require(numeric(value));
        return new BigDecimal(value);
    }

    private static void require(boolean valid) {
        if (!valid) {
            throw invalid();
        }
    }

    private static AstraException invalid() {
        return new AstraException(ErrorCode.E_RELATION, "表格列、条件或数值无效，或超过十万行扫描上限");
    }
}
