package com.company.hrms.astra.store.pg.notify;

import com.company.hrms.astra.store.pg.mapper.NotificationMapper;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.util.Objects;

/** PostgreSQL 通知发布端，可共享。持久状态只发布失效或唤醒信号，正文只接收认证密文。 */
public final class PgNotifications {
    private static final int MAX_PAYLOAD_BYTES = 7999;
    private static final JsonMapper JSON = new JsonMapper();
    private final NotificationMapper mapper;

    public PgNotifications(NotificationMapper mapper) {
        this.mapper = mapper;
    }

    public void committed(String sessionKey) {
        publish(new Signal(Kind.LEDGER, sessionKey, null));
    }

    public void wake(String sessionKey) {
        publish(new Signal(Kind.WAKE, sessionKey, null));
    }

    public void approvalsChanged() {
        publish(new Signal(Kind.APPROVALS, null, null));
    }

    public void encryptedText(String sessionKey, String ciphertext) {
        publish(new Signal(Kind.TEXT, sessionKey, ciphertext));
    }

    private void publish(Signal signal) {
        try {
            String payload = JSON.writeValueAsString(signal);
            if (payload.getBytes(StandardCharsets.UTF_8).length > MAX_PAYLOAD_BYTES) {
                throw new IllegalArgumentException("PostgreSQL 通知超过字节上限");
            }
            mapper.notify(payload);
        } catch (JsonProcessingException cause) {
            throw new IllegalStateException("无法编码 PostgreSQL 通知", cause);
        }
    }

    static Signal decode(String payload) throws JsonProcessingException {
        return JSON.readValue(payload, Signal.class);
    }

    /** 数据库通知支持的有限消息类型。 */
    public enum Kind { LEDGER, WAKE, APPROVALS, TEXT }

    /** 按当前数据库 Schema 路由的信号，仅 TEXT 类型携带加密正文。 */
    public record Signal(Kind kind, String sessionKey, String ciphertext) {
        public Signal {
            Objects.requireNonNull(kind);
            if (kind != Kind.APPROVALS && (sessionKey == null || sessionKey.isBlank() || sessionKey.length() > 64)) {
                throw new IllegalArgumentException("通知会话标识无效");
            }
            if ((kind == Kind.TEXT) != (ciphertext != null)) {
                throw new IllegalArgumentException("通知密文类型无效");
            }
        }
    }

    /** LISTEN 已提交，订阅方此时重新读取持久状态可以覆盖断线窗口。 */
    public record Listening() {
    }
}
