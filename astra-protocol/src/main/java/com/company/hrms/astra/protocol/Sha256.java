package com.company.hrms.astra.protocol;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Objects;

/** 使用 JDK 摘要实现，生成可持久化的小写十六进制 SHA-256 值。 */
public final class Sha256 {

    private static final int HEX_LENGTH = 64;

    private Sha256() {
    }

    public static String hex(byte[] input) {
        Objects.requireNonNull(input, "input");
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(input);
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException cause) {
            throw new IllegalStateException("JDK 未提供 SHA-256", cause);
        }
    }

    /** 校验账本摘要是否由 64 个小写十六进制字符组成。 */
    public static boolean isValidHex(String hex) {
        if (hex == null || hex.length() != HEX_LENGTH) {
            return false;
        }
        int invalid = 0;
        for (int index = 0; index < HEX_LENGTH; index++) {
            char character = hex.charAt(index);
            // 任一差值为负即超出该区间，汇总整段后再返回，避免按首个非法字符提前退出。
            int outsideDigits = (character - '0') | ('9' - character);
            int outsideLetters = (character - 'a') | ('f' - character);
            invalid |= (outsideDigits & outsideLetters) >>> 31;
        }
        return invalid == 0;
    }

    /** 校验格式后比较等长的摘要字节，比较时间与内容是否相同无关。 */
    public static boolean constantTimeEquals(String expectedHex, String actualHex) {
        if (!isValidHex(expectedHex) || !isValidHex(actualHex)) {
            return false;
        }
        return MessageDigest.isEqual(expectedHex.getBytes(StandardCharsets.US_ASCII),
                actualHex.getBytes(StandardCharsets.US_ASCII));
    }
}
