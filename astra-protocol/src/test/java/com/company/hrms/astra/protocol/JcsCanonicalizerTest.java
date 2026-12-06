package com.company.hrms.astra.protocol;

import com.fasterxml.jackson.databind.node.DoubleNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class JcsCanonicalizerTest {

    @Test
    void sortsEveryObjectByUtf16WithoutReorderingArrays() {
        String json = """
                {"\\uE000":"bmp","\\ud800\\udc00":"supplementary","b":[{"y":2,"a":1},3,2],
                 "a":null,"\\u20ac":true,"\\r":"control"}
                """;
        String expected = "{\"\\r\":\"control\",\"a\":null,\"b\":[{\"a\":1,\"y\":2},3,2],"
                + "\"€\":true,\"𐀀\":\"supplementary\",\"\uE000\":\"bmp\"}";

        assertThat(JcsCanonicalizer.canonicalize(json)).containsExactly(expected.getBytes(UTF_8));
    }

    @Test
    void normalizesEscapesWithoutChangingUnicodeOrEscapingForwardSlash() {
        String input = "\"\\u00e9 e\\u0301\\/\\\"\\\\\\r\\n\\t\\f\\b\\u000F\"";
        String expected = "\"é e\u0301/\\\"\\\\\\r\\n\\t\\f\\b\\u000f\"";

        assertThat(canonical(input)).isEqualTo(expected);
    }

    @Test
    void normalizesJsonNumbersUsingBinary64Semantics() {
        String input = "[333333333.33333329,1E30,4.50,2e-3,0.000000000000000000000000001,"
                + "9007199254740993,-0,1e-400]";

        assertThat(canonical(input)).isEqualTo("[333333333.3333333,1e+30,4.5,0.002,1e-27,9007199254740992,0,0]");
    }

    // RFC 8785 附录 B 的有限数值用例覆盖二进制边界和最短十进制的舍入策略。
    @ParameterizedTest
    @CsvSource({
        "0000000000000000, 0",
        "8000000000000000, 0",
        "0000000000000001, 5e-324",
        "8000000000000001, -5e-324",
        "7fefffffffffffff, 1.7976931348623157e+308",
        "ffefffffffffffff, -1.7976931348623157e+308",
        "4340000000000000, 9007199254740992",
        "c340000000000000, -9007199254740992",
        "4430000000000000, 295147905179352830000",
        "44b52d02c7e14af5, 9.999999999999997e+22",
        "44b52d02c7e14af6, 1e+23",
        "44b52d02c7e14af7, 1.0000000000000001e+23",
        "444b1ae4d6e2ef4e, 999999999999999700000",
        "444b1ae4d6e2ef4f, 999999999999999900000",
        "444b1ae4d6e2ef50, 1e+21",
        "3eb0c6f7a0b5ed8c, 9.999999999999997e-7",
        "3eb0c6f7a0b5ed8d, 0.000001",
        "41b3de4355555553, 333333333.3333332",
        "41b3de4355555554, 333333333.33333325",
        "41b3de4355555555, 333333333.3333333",
        "41b3de4355555556, 333333333.3333334",
        "41b3de4355555557, 333333333.33333343",
        "becbf647612f3696, -0.0000033333333333333333",
        "43143ff3c1cb0959, 1424953923781206.2"
    })
    void matchesRfcNumberVectors(String bits, String expected) {
        double number = Double.longBitsToDouble(Long.parseUnsignedLong(bits, 16));

        assertThat(new String(JcsCanonicalizer.canonicalize(DoubleNode.valueOf(number)), UTF_8))
                .isEqualTo(expected);
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "", "{\"a\":1,\"\\u0061\":2}", "{\"x\":{\"a\":1,\"a\":2}}",
        "true false", "01", "1e309", "NaN", "Infinity",
        "\"\\ud800\"", "{\"\\udc00\":0}"
    })
    void rejectsInputsWithoutAValidCanonicalRepresentation(String input) {
        assertThatThrownBy(() -> canonical(input))
                .isInstanceOfSatisfying(AstraException.class, failure ->
                        assertThat(failure.code()).isEqualTo(ErrorCode.E_RELATION));
    }

    @Test
    void rejectsNonFiniteProgrammaticNodes() {
        for (double invalid : new double[]{Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY}) {
            assertThatThrownBy(() -> JcsCanonicalizer.canonicalize(DoubleNode.valueOf(invalid)))
                    .isInstanceOfSatisfying(AstraException.class, failure ->
                            assertThat(failure.code()).isEqualTo(ErrorCode.E_RELATION));
        }
    }

    private static String canonical(String input) {
        return new String(JcsCanonicalizer.canonicalize(input), UTF_8);
    }
}
