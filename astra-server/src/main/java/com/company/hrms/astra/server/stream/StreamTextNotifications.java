package com.company.hrms.astra.server.stream;

import com.company.hrms.astra.protocol.Aes256Gcm;
import com.company.hrms.astra.store.pg.notify.PgNotifications;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;

/** 将内核已验收的正文以认证密文传输。账本中的完整回复用于断线后的恢复。 */
@Component
public final class StreamTextNotifications {
    private static final Logger LOG = LoggerFactory.getLogger(StreamTextNotifications.class);
    // 每个 UTF-16 单元最多占 3 个 UTF-8 字节。预留认证标签、Base64 和 JSON 信封的空间。
    private static final int CHUNK_UNITS = 1_800;
    private static final String TEXT_AAD = "astra-sse-text-v2:";
    private static final int FRAME_HEADER_BYTES = Long.BYTES + Integer.BYTES;

    private final Aes256Gcm cipher;
    private final PgNotifications notifications;

    public StreamTextNotifications(Aes256Gcm cipher, PgNotifications notifications) {
        this.cipher = cipher;
        this.notifications = notifications;
    }

    public void publish(String sessionKey, long assistantSeq, List<String> chunks) {
        try {
            // 按原分片边界发送，跨分片的代理对须整体编码。偏移以 UTF-16 单元计，与浏览器字符串一致。
            String text = String.join("", chunks);
            int start = 0;
            int boundary = 0;
            for (String chunk : chunks) {
                boundary += chunk.length();
                while (start < boundary) {
                    int end = start + Math.min(CHUNK_UNITS, boundary - start);
                    if (end < text.length() && Character.isSurrogatePair(text.charAt(end - 1), text.charAt(end))) {
                        end--;
                    }
                    if (end == start) {
                        break;
                    }
                    publishFrame(sessionKey, assistantSeq, start, text.substring(start, end));
                    start = end;
                }
            }
        } catch (RuntimeException unavailable) {
            // 增量发生在回复落账之后，广播失败不能把已提交的回复误判成失败。
            LOG.warn("pgTextNotificationFailure sessionKey={} rlzyId=- traceId=- failureType={}",
                    sessionKey, unavailable.getClass().getSimpleName());
        }
    }

    private void publishFrame(String sessionKey, long assistantSeq, int offset, String text) {
        byte[] fragment = text.getBytes(StandardCharsets.UTF_8);
        byte[] frame = ByteBuffer.allocate(FRAME_HEADER_BYTES + fragment.length)
                .putLong(assistantSeq).putInt(offset).put(fragment).array();
        String ciphertext = Base64.getEncoder().encodeToString(cipher.encrypt(frame, aad(sessionKey)));
        notifications.encryptedText(sessionKey, ciphertext);
    }

    SseHub.Delta decrypt(PgNotifications.Signal message) {
        byte[] ciphertext = Base64.getDecoder().decode(message.ciphertext());
        byte[] frame = cipher.decrypt(ciphertext, aad(message.sessionKey()));
        if (frame.length <= FRAME_HEADER_BYTES) {
            throw new IllegalArgumentException("正文分片信封无效");
        }
        var data = ByteBuffer.wrap(frame);
        long assistantSeq = data.getLong();
        int offset = data.getInt();
        String text = new String(frame, FRAME_HEADER_BYTES, data.remaining(), StandardCharsets.UTF_8);
        return new SseHub.Delta(text, assistantSeq, offset);
    }

    private static byte[] aad(String sessionKey) {
        // 与工资条明细的认证域区分，并禁止把一个会话的密文投给另一会话。
        return (TEXT_AAD + sessionKey).getBytes(StandardCharsets.UTF_8);
    }
}
