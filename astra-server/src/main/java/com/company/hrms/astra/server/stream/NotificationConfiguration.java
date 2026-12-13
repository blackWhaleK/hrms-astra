package com.company.hrms.astra.server.stream;

import com.company.hrms.astra.store.db.notify.RedisBroadcast;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

/** 每个副本独立订阅同一通道。由 Spring 的生命周期依次排空执行器、退订、关闭 SSE。 */
@Configuration(proxyBeanMethods = false)
public class NotificationConfiguration {
    private static final int SUBSCRIPTION_PHASE = Integer.MAX_VALUE - 110;
    private static final int QUEUE_CAPACITY = 4096;

    @Bean
    RedisBroadcast redisBroadcast(StringRedisTemplate redis, ApplicationEventPublisher events,
                                  @Value("${astra.redis.channel-prefix:astra:notify}") String prefix) {
        return new RedisBroadcast(redis, events, prefix);
    }

    @Bean
    ThreadPoolTaskExecutor notificationDispatch() {
        // 正文帧按订阅顺序交给 SSE，避免线程调度重排同一会话的偏移。
        var dispatch = new ThreadPoolTaskExecutor();
        dispatch.setThreadNamePrefix("astra-redis-");
        dispatch.setCorePoolSize(1);
        dispatch.setMaxPoolSize(1);
        dispatch.setQueueCapacity(QUEUE_CAPACITY);
        dispatch.setPhase(SUBSCRIPTION_PHASE - 1);
        return dispatch;
    }

    @Bean
    RedisMessageListenerContainer notifications(RedisConnectionFactory factory, RedisBroadcast bridge,
            @Qualifier("notificationDispatch") ThreadPoolTaskExecutor dispatch) {
        var container = new RedisMessageListenerContainer() {
            @Override public int getPhase() {
                return SUBSCRIPTION_PHASE;
            }
        };
        container.setConnectionFactory(factory);
        container.setTaskExecutor(dispatch);
        container.addMessageListener(bridge, new ChannelTopic(bridge.channel()));
        return container;
    }
}
