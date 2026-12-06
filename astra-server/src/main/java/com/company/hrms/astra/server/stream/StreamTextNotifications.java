package com.company.hrms.astra.server.stream;

import com.company.hrms.astra.protocol.Aes256Gcm;
import com.company.hrms.astra.store.pg.notify.PgNotifications;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

/** 将内核已验收的正文以认证密文传输。账本中的完整回复用于断线后的恢复。 */
@Component
public final class StreamTextNotifications {
    private static final Logger LOG = LoggerFactory.getLogger(StreamTextNotifications.class);
    // 每个 UTF-16 单元最多占 3 个 UTF-8 字节。预留认证标签、Base64 和 JSON 信封的空间。
    private static final int CHUNK_UNITS = 1_800;
    private static final String TEXT_AAD = "astra-sse-text-v1:";

    private final Aes256Gcm cipher;
    private final PgNotifications notifications;

    public StreamTextNotifications(Aes256Gcm cipher, PgNotifications notifications) {
        this.cipher = cipher;
        this.notifications = notifications;
    }

    public void publish(String sessionKey, String text) {
        try {
            for (int start = 0; start < text.length(); ) {
                int end = Math.min(start + CHUNK_UNITS, text.length());
                if (end < text.length() && Character.isSurrogatePair(text.charAt(end - 1), text.charAt(end))) {
                    end--;
                }
                byte[] fragment = text.substring(start, end).getBytes(StandardCharsets.UTF_8);
                String ciphertext = Base64.getEncoder().encodeToString(cipher.encrypt(fragment, aad(sessionKey)));
                notifications.encryptedText(sessionKey, ciphertext);
                start = end;
            }
        } catch (RuntimeException unavailable) {
            // 增量发生在回复落账之后，广播失败不能把已提交的回复误判成失败。
            LOG.warn("pgTextNotificationFailure sessionKey={} rlzyId=- traceId=- failureType={}",
                    sessionKey, unavailable.getClass().getSimpleName());
        }
    }

    String decrypt(PgNotifications.Signal message) {
        byte[] ciphertext = Base64.getDecoder().decode(message.ciphertext());
        return new String(cipher.decrypt(ciphertext, aad(message.sessionKey())), StandardCharsets.UTF_8);
    }

    private static byte[] aad(String sessionKey) {
        // 与工资条明细的认证域区分，并禁止把一个会话的密文投给另一会话。
        return (TEXT_AAD + sessionKey).getBytes(StandardCharsets.UTF_8);
    }
}
