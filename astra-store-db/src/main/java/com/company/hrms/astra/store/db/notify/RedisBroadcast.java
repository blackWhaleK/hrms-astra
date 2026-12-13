package com.company.hrms.astra.store.db.notify;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.json.JsonMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.data.redis.connection.Message;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.data.redis.connection.SubscriptionListener;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.io.IOException;

/** 无本地游标的跨副本通知桥。只广播会话键、类型与已加密的正文帧，数据库仍是唯一恢复依据。 */
public final class RedisBroadcast implements MessageListener, SubscriptionListener {
    private static final Logger LOG = LoggerFactory.getLogger(RedisBroadcast.class);
    private static final JsonMapper JSON = new JsonMapper();

    private final StringRedisTemplate redis;
    private final ApplicationEventPublisher events;
    private final String channel;

    public RedisBroadcast(StringRedisTemplate redis, ApplicationEventPublisher events, String prefix) {
        this.redis = redis;
        this.events = events;
        this.channel = prefix + ":v1";
    }

    public String channel() {
        return channel;
    }

    @EventListener
    public void send(DbNotifications.Outbound committed) {
        var signal = committed.signal();
        try {
            redis.convertAndSend(channel, JSON.writeValueAsString(signal));
        } catch (JsonProcessingException | RuntimeException failure) {
            // 事务已提交。广播故障不能让客户端重试写入，本副本继续按账本刷新。
            LOG.warn("redisPublishFailure sessionKey={} rlzyId=- traceId=- failureType={}",
                    signal.sessionKey(), failure.getClass().getSimpleName());
            events.publishEvent(signal);
        }
    }

    @Override
    public void onMessage(Message message, byte[] pattern) {
        try {
            events.publishEvent(JSON.readValue(message.getBody(), DbNotifications.Signal.class));
        } catch (IOException | RuntimeException invalid) {
            LOG.warn("redisDispatchFailure sessionKey=- rlzyId=- traceId=- failureType={}",
                    invalid.getClass().getSimpleName());
        }
    }

    @Override
    public void onChannelSubscribed(byte[] subscribed, long count) {
        // 在首次订阅或重连收到确认后才补拉，消除先查询、后订阅之间的丢消息窗口。
        events.publishEvent(new DbNotifications.Listening());
    }
}
