package com.company.hrms.astra.server.stream;

import com.company.hrms.astra.protocol.Actor;
import com.company.hrms.astra.server.session.SessionViews;
import com.company.hrms.astra.spi.SpiChecks;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.time.Duration;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/** SSE 接入层。每条连接串行写入，通过持久化序号重放及去重。 */
@Component
public final class SseHub {
    private static final Logger LOG = LoggerFactory.getLogger(SseHub.class);
    private static final Duration TIMEOUT = Duration.ofMinutes(2);
    private static final int SENDER_THREADS = 4;
    private static final int QUEUE_SIZE = 128;

    private final SessionUpdates updates;
    private final SessionViews views;
    private final ThreadPoolExecutor sends = new ThreadPoolExecutor(SENDER_THREADS, SENDER_THREADS, 0, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(QUEUE_SIZE));

    public SseHub(SessionUpdates updates, SessionViews views) {
        this.updates = updates;
        this.views = views;
    }

    public SseEmitter open(String key, Actor actor, long after, String traceId) throws IOException {
        SpiChecks.require(after >= 0, "after");
        views.owned(key, actor);
        var client = new Client(key, actor, after, traceId);
        client.emitter.send(SseEmitter.event().comment("connected"));
        // 先订阅再读取账本。两个步骤之间提交的事件仍由游标覆盖，且只发送一次。
        client.subscription = updates.subscribe(key, client::offer);
        if (client.closed.get()) {
            client.subscription.close();
        }
        client.offer(new SessionUpdates.Committed(key));
        return client.emitter;
    }

    @PreDestroy
    void stop() {
        sends.shutdownNow();
    }

    private final class Client {
        private final String key;
        private final Actor actor;
        private final String traceId;
        private final SseEmitter emitter = new SseEmitter(TIMEOUT.toMillis());
        private final ArrayBlockingQueue<SessionUpdates.Update> pending = new ArrayBlockingQueue<>(QUEUE_SIZE);
        private final AtomicBoolean draining = new AtomicBoolean();
        private final AtomicBoolean closed = new AtomicBoolean();
        private volatile SessionUpdates.Subscription subscription;
        private long cursor;

        private Client(String key, Actor actor, long after, String traceId) {
            this.key = key;
            this.actor = actor;
            cursor = after;
            this.traceId = traceId;
            emitter.onCompletion(this::close);
            emitter.onTimeout(this::close);
            emitter.onError(error -> close());
        }

        private void offer(SessionUpdates.Update update) {
            if (closed.get()) {
                return;
            }
            if (pending.offer(update)) {
                schedule();
            } else {
                close();
            }
        }

        private void schedule() {
            if (!closed.get() && draining.compareAndSet(false, true)) {
                try {
                    sends.execute(this::drain);
                } catch (RejectedExecutionException busy) {
                    close();
                }
            }
        }

        private void drain() {
            try {
                for (SessionUpdates.Update update; !closed.get() && (update = pending.poll()) != null; ) {
                    if (update instanceof SessionUpdates.Text text) {
                        emitter.send(SseEmitter.event().name("text_delta").data(new Delta(text.delta())));
                    } else {
                        replay();
                    }
                }
            } catch (IOException | RuntimeException failure) {
                LOG.info("sseClosed sessionKey={} rlzyId={} traceId={} failureType={}",
                        key, actor.rlzyId(), traceId, failure.getClass().getSimpleName());
                close();
            } finally {
                draining.set(false);
                if (!pending.isEmpty()) {
                    schedule();
                }
            }
        }

        private void replay() throws IOException {
            for (var row : views.snapshot(key, actor).events()) {
                var event = row.event();
                if (event.seq() > cursor && !closed.get()) {
                    // 仅发送事件的公开形态，账本密文字节由授权详情端点独立处理。
                    emitter.send(SseEmitter.event().name("ledger").id(Long.toString(event.seq())).data(event));
                    cursor = event.seq();
                }
            }
        }

        private void close() {
            if (closed.compareAndSet(false, true)) {
                if (subscription != null) {
                    subscription.close();
                }
                pending.clear();
                emitter.complete();
            }
        }
    }

    /** SSE 文本增量载荷，无可重放序号。 */
    public record Delta(String text) {
    }
}
