package com.company.hrms.astra.server.stream;

import java.util.function.Consumer;

/** 会话提交与验收文本推送端口。订阅实现可以替换为跨副本广播。 */
public interface SessionUpdates {
    void publish(Update update);

    Subscription subscribe(String sessionKey, Consumer<Update> listener);

    /** 按会话路由的消息，文本增量没有持久化游标。 */
    sealed interface Update permits Committed, Text {
        String sessionKey();
    }

    /** 账本推进通知。订阅者从账本按持久化游标补齐。 */
    record Committed(String sessionKey) implements Update {
    }

    /** 内核验收后发送的正文增量。 */
    record Text(String sessionKey, String delta) implements Update {
    }

    /** 幂等取消订阅，关闭无需处理受检异常。 */
    interface Subscription extends AutoCloseable {
        @Override
        void close();
    }
}
