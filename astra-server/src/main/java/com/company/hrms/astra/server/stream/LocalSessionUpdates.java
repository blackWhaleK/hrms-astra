package com.company.hrms.astra.server.stream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/** 进程内的并发订阅注册表。监听器只接收通知，具体 I/O 由 SSE 层调度。 */
@Component
public final class LocalSessionUpdates implements SessionUpdates {
    private static final Logger LOG = LoggerFactory.getLogger(LocalSessionUpdates.class);
    private final ConcurrentHashMap<String, Set<Consumer<Update>>> listeners = new ConcurrentHashMap<>();

    @Override
    public void publish(Update update) {
        var subscribers = listeners.get(update.sessionKey());
        if (subscribers != null) {
            for (var listener : subscribers) {
                try {
                    listener.accept(update);
                } catch (RuntimeException failure) {
                    // 通知发生在事务提交后，订阅故障不能改变追加操作的结果。
                    LOG.warn("sessionNotificationFailure sessionKey={} rlzyId=- traceId=- failureType={}",
                            update.sessionKey(), failure.getClass().getSimpleName());
                }
            }
        }
    }

    @Override
    public Subscription subscribe(String sessionKey, Consumer<Update> listener) {
        listeners.compute(sessionKey, (key, subscribers) -> {
            var set = subscribers == null ? ConcurrentHashMap.<Consumer<Update>>newKeySet() : subscribers;
            set.add(listener);
            return set;
        });
        return () -> listeners.computeIfPresent(sessionKey, (key, subscribers) -> {
            subscribers.remove(listener);
            return subscribers.isEmpty() ? null : subscribers;
        });
    }
}
