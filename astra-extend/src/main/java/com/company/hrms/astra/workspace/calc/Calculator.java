package com.company.hrms.astra.workspace.calc;

import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.protocol.ErrorCode;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** 不依赖脚本引擎的十进制与日期计算器，每次表达式独占解析游标。 */
public final class Calculator {
    private static final int DEFAULT_SCALE = 4;
    private static final int MAX_SCALE = 12;
    private static final int GUARD_SCALE = 36;
    private static final int MAX_DEPTH = 64;
    private static final int MAX_LENGTH = 2048;
    private static final int MAX_DIGITS = 1024;
    private static final int MAX_EXPONENT = 100;
    private static final RoundingMode ROUNDING = RoundingMode.HALF_UP;

    public ObjectNode evaluate(JsonNode args) {
        try {
            if (args.has("dateOp")) {
                require(!args.has("expression") && !args.has("values"));
                return date(args.get("dateOp"));
            }
            int scale = args.path("scale").asInt(DEFAULT_SCALE);
            require(scale >= 0 && scale <= MAX_SCALE);
            String expression = args.path("expression").asText("SUM(values)");
            require(!expression.isBlank() && expression.length() <= MAX_LENGTH);
            var values = new ArrayList<BigDecimal>();
            for (var value : args.path("values")) {
                require(value.isNumber());
                values.add(bounded(value.decimalValue()));
            }
            var parser = new Parser(expression, values);
            BigDecimal result = parser.sum();
            require(parser.end());
            return JsonNodeFactory.instance.objectNode().put("result", result.setScale(scale, ROUNDING));
        } catch (ArithmeticException | DateTimeException | NumberFormatException cause) {
            throw new AstraException(ErrorCode.E_RELATION, "算术或日期参数无效", Map.of(), cause);
        }
    }

    private static ObjectNode date(JsonNode op) {
        var start = LocalDate.parse(op.path("startDate").asText());
        var result = JsonNodeFactory.instance.objectNode();
        if ("add_days".equals(op.path("kind").asText())) {
            require(op.path("days").isIntegralNumber());
            return result.put("result", start.plusDays(op.get("days").longValue()).toString());
        }
        var end = LocalDate.parse(op.path("endDate").asText());
        long days = ChronoUnit.DAYS.between(start, end);
        if ("diff_days".equals(op.path("kind").asText())) {
            return result.put("result", days);
        }
        require("workdays_approx".equals(op.path("kind").asText()) && days >= 0);
        // 与 diff_days 一样使用左闭右开区间，只排除周末，不推断节假日与调休。
        long count = days / 7 * 5;
        for (int i = 0; i < days % 7; i++) {
            if (start.plusDays(i).getDayOfWeek().getValue() <= 5) {
                count++;
            }
        }
        return result.put("result", count);
    }

    private static BigDecimal bounded(BigDecimal n) {
        require(n.precision() <= MAX_DIGITS && Math.abs((long) n.scale()) <= MAX_DIGITS);
        return n;
    }

    private static void require(boolean valid) {
        if (!valid) {
            throw new AstraException(ErrorCode.E_RELATION, "表达式或计算参数无效");
        }
    }

    private static final class Parser {
        private final String input;
        private final List<BigDecimal> values;
        private int cursor;
        private int depth;

        Parser(String input, List<BigDecimal> values) {
            this.input = input;
            this.values = values;
        }

        boolean end() {
            while (cursor < input.length() && Character.isWhitespace(input.charAt(cursor))) {
                cursor++;
            }
            return cursor == input.length();
        }

        boolean take(char token) {
            if (end() || input.charAt(cursor) != token) {
                return false;
            }
            cursor++;
            return true;
        }

        BigDecimal sum() {
            var n = product();
            while (true) {
                if (take('+')) {
                    n = bounded(n.add(product()));
                } else if (take('-')) {
                    n = bounded(n.subtract(product()));
                } else {
                    return n;
                }
            }
        }

        BigDecimal product() {
            var n = unary();
            while (true) {
                if (take('*')) {
                    n = bounded(n.multiply(unary()));
                } else if (take('/')) {
                    n = bounded(n.divide(unary(), GUARD_SCALE, ROUNDING));
                } else if (take('%')) {
                    n = bounded(n.remainder(unary()));
                } else {
                    return n;
                }
            }
        }

        BigDecimal unary() {
            require(++depth <= MAX_DEPTH);
            try {
                if (take('-')) {
                    return unary().negate();
                }
                if (take('+')) {
                    return unary();
                }
                var base = primary();
                if (!take('^')) {
                    return base;
                }
                int exponent = unary().intValueExact();
                require(exponent >= -MAX_EXPONENT && exponent <= MAX_EXPONENT);
                var power = bounded(base.pow(Math.abs(exponent)));
                return exponent < 0 ? BigDecimal.ONE.divide(power, GUARD_SCALE, ROUNDING) : power;
            } finally {
                depth--;
            }
        }

        BigDecimal primary() {
            if (take('(')) {
                var value = sum();
                require(take(')'));
                return value;
            }
            require(!end());
            int start = cursor;
            if (Character.isLetter(input.charAt(cursor))) {
                while (cursor < input.length() && Character.isLetter(input.charAt(cursor))) {
                    cursor++;
                }
                return function(input.substring(start, cursor).toUpperCase(Locale.ROOT));
            }
            while (cursor < input.length() && "0123456789.".indexOf(input.charAt(cursor)) >= 0) {
                cursor++;
            }
            return bounded(new BigDecimal(input.substring(start, cursor)));
        }

        BigDecimal function(String name) {
            require(take('('));
            List<BigDecimal> params = new ArrayList<>();
            if (take(')')) {
                params.addAll(values);
            } else if (input.regionMatches(true, cursor, "values", 0, 6)) {
                cursor += 6;
                require(take(')'));
                params.addAll(values);
            } else {
                do {
                    params.add(sum());
                } while (take(','));
                require(take(')'));
            }
            require(!params.isEmpty());
            var first = params.get(0);
            return bounded(switch (name) {
                case "ROUND" -> {
                    require(params.size() <= 2);
                    int scale = params.size() == 2 ? params.get(1).intValueExact() : 0;
                    require(scale >= 0 && scale <= MAX_SCALE);
                    yield first.setScale(scale, ROUNDING);
                }
                case "ABS" -> {
                    require(params.size() == 1);
                    yield first.abs();
                }
                case "MIN" -> java.util.Collections.min(params);
                case "MAX" -> java.util.Collections.max(params);
                case "SUM" -> params.stream().reduce(BigDecimal.ZERO, BigDecimal::add);
                case "AVG" -> params.stream().reduce(BigDecimal.ZERO, BigDecimal::add)
                        .divide(BigDecimal.valueOf(params.size()), GUARD_SCALE, ROUNDING);
                default -> throw new AstraException(ErrorCode.E_RELATION, "不支持的算术函数");
            });
        }
    }
}
