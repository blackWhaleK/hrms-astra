package com.company.hrms.astra.protocol;

import java.math.BigDecimal;
import java.math.RoundingMode;

final class JcsNumber {

    private static final int MAX_SIGNIFICANT_DIGITS = 17;
    private static final int MIN_PLAIN_EXPONENT = -6;
    private static final int MAX_PLAIN_EXPONENT = 20;
    static final long MAX_SAFE_INTEGER = (1L << 53) - 1;

    private JcsNumber() {
    }

    static String format(double value) {
        ProtocolFields.require(Double.isFinite(value), "json.number");
        if (Math.abs(value) <= MAX_SAFE_INTEGER && value == (long) value) {
            return Long.toString((long) value);
        }
        BigDecimal decimal = shortestRoundTrip(Math.abs(value));
        int exponent = decimal.precision() - decimal.scale() - 1;
        String magnitude = formatMagnitude(decimal, exponent);
        return value < 0 ? "-" + magnitude : magnitude;
    }

    private static String formatMagnitude(BigDecimal decimal, int exponent) {
        if (exponent >= MIN_PLAIN_EXPONENT && exponent <= MAX_PLAIN_EXPONENT) {
            return decimal.toPlainString();
        }
        String digits = decimal.unscaledValue().toString();
        String significand = digits.length() == 1 ? digits : digits.charAt(0) + "." + digits.substring(1);
        return significand + "e" + (exponent >= 0 ? "+" : "") + exponent;
    }

    private static BigDecimal shortestRoundTrip(double positive) {
        // 从二进制值的精确十进制展开出发，逐位检查能否回到同一 double。
        BigDecimal exact = new BigDecimal(positive);
        int exponent = exact.precision() - exact.scale() - 1;
        for (int digits = 1; digits <= MAX_SIGNIFICANT_DIGITS; digits++) {
            int scale = digits - exponent - 1;
            BigDecimal nearest = exact.setScale(scale, RoundingMode.HALF_EVEN);
            if (nearest.doubleValue() == positive) {
                return nearest.stripTrailingZeros();
            }
            // 二进制舍入区间可能不对称，最近的十进制落在区间外时仍须检查另一侧。
            RoundingMode otherSide = nearest.compareTo(exact) < 0 ? RoundingMode.CEILING : RoundingMode.FLOOR;
            BigDecimal alternative = exact.setScale(scale, otherSide);
            if (alternative.doubleValue() == positive) {
                return alternative.stripTrailingZeros();
            }
        }
        throw new IllegalStateException("有限 double 必须能以至多 17 位有效数字往返");
    }
}
