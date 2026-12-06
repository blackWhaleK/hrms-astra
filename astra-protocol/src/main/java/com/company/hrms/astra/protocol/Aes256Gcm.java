package com.company.hrms.astra.protocol;

import javax.crypto.AEADBadTagException;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.Map;

/**
 * 对敏感明细执行 AES-256-GCM 认证加密。密文格式为 12 字节 nonce、密文正文和 16 字节认证标签。
 * 实例保留密钥快照，每次调用独立创建 Cipher，可供多个线程共享。
 */
public final class Aes256Gcm {

    private static final String KEY_ALGORITHM = "AES";
    private static final String CIPHER_TRANSFORMATION = "AES/GCM/NoPadding";
    private static final int KEY_BYTES = 32;
    private static final int NONCE_BYTES = 12;
    private static final int TAG_BITS = 128;
    private static final int TAG_BYTES = TAG_BITS / Byte.SIZE;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final SecretKeySpec key;

    public Aes256Gcm(byte[] keyBytes) {
        ProtocolFields.require(keyBytes != null && keyBytes.length == KEY_BYTES, "key");
        key = new SecretKeySpec(keyBytes, KEY_ALGORITHM);
    }

    public static Aes256Gcm fromBase64(String encodedKey) {
        ProtocolFields.requireText(encodedKey, "key");
        byte[] decoded;
        try {
            decoded = Base64.getDecoder().decode(encodedKey);
        } catch (IllegalArgumentException cause) {
            throw new AstraException(ErrorCode.E_RELATION, "AES 密钥的 Base64 编码无效",
                    Map.of("field", "key"), cause);
        }
        try {
            return new Aes256Gcm(decoded);
        } finally {
            Arrays.fill(decoded, (byte) 0);
        }
    }

    public byte[] encrypt(byte[] plaintext, byte[] associatedData) {
        ProtocolFields.require(plaintext != null, "plaintext");
        // 同一密钥下复用 nonce 会破坏 GCM 的机密性与认证性，因此每次加密都独立生成。
        byte[] nonce = new byte[NONCE_BYTES];
        RANDOM.nextBytes(nonce);
        try {
            Cipher cipher = cipher(Cipher.ENCRYPT_MODE, nonce, associatedData);
            byte[] encrypted = cipher.doFinal(plaintext);
            return ByteBuffer.allocate(nonce.length + encrypted.length).put(nonce).put(encrypted).array();
        } catch (GeneralSecurityException cause) {
            throw new IllegalStateException("无法执行 AES-256-GCM 加密", cause);
        }
    }

    public byte[] decrypt(byte[] ciphertext, byte[] associatedData) {
        if (ciphertext == null || ciphertext.length < NONCE_BYTES + TAG_BYTES) {
            throw new AstraException(ErrorCode.E_LEDGER_INTEGRITY, "敏感明细密文格式无效", Map.of());
        }
        byte[] nonce = Arrays.copyOf(ciphertext, NONCE_BYTES);
        try {
            Cipher cipher = cipher(Cipher.DECRYPT_MODE, nonce, associatedData);
            // 一次性验证标签后才返回明文，避免释放尚未认证的内容。
            return cipher.doFinal(ciphertext, NONCE_BYTES, ciphertext.length - NONCE_BYTES);
        } catch (AEADBadTagException cause) {
            throw new AstraException(ErrorCode.E_LEDGER_INTEGRITY, "敏感明细认证失败", Map.of(), cause);
        } catch (GeneralSecurityException cause) {
            throw new IllegalStateException("无法执行 AES-256-GCM 解密", cause);
        }
    }

    private Cipher cipher(int mode, byte[] nonce, byte[] associatedData) throws GeneralSecurityException {
        // 调用方可传入会话和事件标识，防止有效密文被移到另一条记录后仍能通过认证。
        ProtocolFields.require(associatedData != null, "associatedData");
        Cipher cipher = Cipher.getInstance(CIPHER_TRANSFORMATION);
        cipher.init(mode, key, new GCMParameterSpec(TAG_BITS, nonce));
        cipher.updateAAD(associatedData);
        return cipher;
    }
}
