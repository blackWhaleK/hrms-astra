package com.company.hrms.astra.store.db.notify;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.Objects;

/** GaussDB 通知发布端，可共享。持久状态只发布失效或唤醒信号，正文只接收认证密文。 */
public final class DbNotifications {
    private final ApplicationEventPublisher publisher;

    public DbNotifications(ApplicationEventPublisher publisher) {
        this.publisher = publisher;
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
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            publisher.publishEvent(new Outbound(signal));
            return;
        }
        // 仅在事务持久化后发布，回滚不能产生唤醒或待办信号。
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                publisher.publishEvent(new Outbound(signal));
            }
        });
    }

    /** 区分本机提交和订阅收到的信号，防止回环发布。 */
    public record Outbound(Signal signal) {
    }

    /** 数据库通知支持的有限消息类型。 */
    public enum Kind { LEDGER, WAKE, APPROVALS, TEXT }

    /** 按部署通道路由的信号，仅 TEXT 类型携带加密正文。 */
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

    /** Redis 已确认订阅，订阅方此时重新读取持久状态可以覆盖断线窗口。 */
    public record Listening() {
    }
}
