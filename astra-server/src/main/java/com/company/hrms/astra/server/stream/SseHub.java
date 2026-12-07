package com.company.hrms.astra.server.stream;

import com.company.hrms.astra.protocol.Actor;
import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.server.session.SessionViews;
import com.company.hrms.astra.spi.SpiChecks;
import com.company.hrms.astra.store.pg.mapper.DecisionIndexMapper;
import com.company.hrms.astra.store.pg.notify.PgNotifications;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.MeterBinder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/** 管理两类 SSE 连接。每个客户端串行发送，监听线程只投递信号。 */
@Component
public final class SseHub implements SmartLifecycle, MeterBinder {
    private static final Logger LOG = LoggerFactory.getLogger(SseHub.class);
    private static final Duration TIMEOUT = Duration.ofMinutes(2);
    private static final int SENDER_THREADS = 4;
    private static final int QUEUE_SIZE = 128;
    private static final int SHUTDOWN_SECONDS = 2;
    private static final String LEDGER_EVENT = "ledger";
    private static final String TEXT_EVENT = "text_delta";
    private static final String APPROVAL_EVENT = "pending_approvals";
    private static final String RECONNECT_EVENT = "reconnect";
    private static final String CONNECTIONS_METRIC = "astra.sse.connections";

    private final SessionViews views;
    private final DecisionIndexMapper approvals;
    private final StreamTextNotifications textNotifications;
    private final Map<String, Set<SessionClient>> sessions = new ConcurrentHashMap<>();
    private final Set<ApprovalClient> approvers = ConcurrentHashMap.newKeySet();
    private final ThreadPoolExecutor sends = new ThreadPoolExecutor(SENDER_THREADS, SENDER_THREADS, 0, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(QUEUE_SIZE), task -> {
                var worker = new Thread(task, "astra-sse-sender");
                worker.setDaemon(true);
                return worker;
            });
    private volatile boolean running;

    public SseHub(SessionViews views, DecisionIndexMapper approvals, StreamTextNotifications textNotifications) {
        this.views = views;
        this.approvals = approvals;
        this.textNotifications = textNotifications;
    }

    @Override
    public void bindTo(MeterRegistry registry) {
        Gauge.builder(CONNECTIONS_METRIC, this, hub -> hub.sessions.values().stream().mapToInt(Set::size).sum())
                .tag("stream", "session").register(registry);
        Gauge.builder(CONNECTIONS_METRIC, this, hub -> hub.approvers.size())
                .tag("stream", "approvals").register(registry);
    }

    public SseEmitter open(String key, Actor actor, long after, String traceId) throws IOException {
        SpiChecks.require(after >= 0, "after");
        views.owned(key, actor);
        var client = new SessionClient(key, actor, after, traceId);
        return register(client, () -> sessions.compute(key, (ignored, subscribers) -> {
            var set = subscribers == null ? ConcurrentHashMap.<SessionClient>newKeySet() : subscribers;
            set.add(client);
            return set;
        }));
    }

    public SseEmitter openApprovals(Actor actor, String traceId) throws IOException {
        var client = new ApprovalClient(actor, traceId);
        return register(client, () -> approvers.add(client));
    }

    private synchronized SseEmitter register(Client client, Runnable add) throws IOException {
        client.emitter.send(SseEmitter.event().comment("connected"));
        if (running) {
            // 初次补拉已排队，先把连接登记在通知分发表中，确保查询期间的提交也能触发刷新。
            add.run();
            client.schedule();
        } else {
            client.emitter.complete();
        }
        return client.emitter;
    }

    @EventListener
    void onNotification(PgNotifications.Signal signal) {
        if (!running) {
            return;
        }
        switch (signal.kind()) {
            case LEDGER -> subscribers(signal.sessionKey()).forEach(client -> client.refresh(Refresh.CHANGED));
            case TEXT -> subscribers(signal.sessionKey()).forEach(client -> client.offer(signal));
            case APPROVALS -> approvers.forEach(client -> client.refresh(Refresh.CHANGED));
            case WAKE -> { /* 调度信号由 SessionRunner 处理。 */ }
        }
    }

    @EventListener
    void onListening(PgNotifications.Listening ignored) {
        sessions.values().forEach(subscribers -> subscribers.forEach(client -> client.refresh(Refresh.FORCE)));
        approvers.forEach(client -> client.refresh(Refresh.FORCE));
    }

    private Set<SessionClient> subscribers(String key) {
        return sessions.getOrDefault(key, Set.of());
    }

    @Override public void start() { running = true; }
    @Override public boolean isRunning() { return running; }
    @Override public int getPhase() { return Integer.MAX_VALUE - 120; }

    @Override
    public void stop() {
        synchronized (this) {
            running = false;
        }
        sessions.values().forEach(subscribers -> subscribers.forEach(Client::finish));
        approvers.forEach(Client::finish);
        sends.shutdown();
        try {
            if (!sends.awaitTermination(SHUTDOWN_SECONDS, TimeUnit.SECONDS)) {
                sends.shutdownNow();
            }
        } catch (InterruptedException interrupted) {
            sends.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }

    private enum Refresh { NONE, CHANGED, FORCE }

    private abstract class Client {
        final SseEmitter emitter = new SseEmitter(TIMEOUT.toMillis());
        final String rlzyId;
        private final String key;
        final String traceId;
        private final AtomicReference<Refresh> refresh = new AtomicReference<>(Refresh.FORCE);
        private final AtomicBoolean draining = new AtomicBoolean();
        private final AtomicBoolean closed = new AtomicBoolean();
        private volatile boolean finishing;

        Client(String key, Actor actor, String traceId) {
            this.key = key;
            rlzyId = actor.rlzyId();
            this.traceId = traceId;
            emitter.onCompletion(this::detach);
            emitter.onTimeout(this::detach);
            emitter.onError(error -> detach());
        }

        final void refresh(Refresh requested) {
            refresh.accumulateAndGet(requested, (pending, next) -> pending == Refresh.FORCE ? pending : next);
            schedule();
        }

        final void schedule() {
            if (!closed.get() && draining.compareAndSet(false, true)) {
                try {
                    sends.execute(this::drain);
                } catch (RejectedExecutionException unavailable) {
                    close();
                }
            }
        }

        final void finish() {
            finishing = true;
            schedule();
        }

        private void drain() {
            try {
                while (!closed.get()) {
                    if (finishing) {
                        if (!running) {
                            emitter.send(SseEmitter.event().name(RECONNECT_EVENT).data(Map.of("reason", "shutdown")));
                        }
                        close();
                        return;
                    }
                    var requested = refresh.getAndSet(Refresh.NONE);
                    if (requested != Refresh.NONE) {
                        sendSnapshot(requested);
                    }
                    if (!sendNextDelta()) {
                        return;
                    }
                }
            } catch (IOException | RuntimeException failure) {
                LOG.info("sseClosed sessionKey={} rlzyId={} traceId={} failureType={}",
                        key, rlzyId, traceId, failure.getClass().getSimpleName());
                close();
            } finally {
                draining.set(false);
                if (finishing || refresh.get() != Refresh.NONE || hasDeltas()) {
                    schedule();
                }
            }
        }

        abstract void sendSnapshot(Refresh requested) throws IOException;
        abstract void unregister();

        boolean sendNextDelta() throws IOException { return false; }
        boolean hasDeltas() { return false; }
        final boolean isClosed() { return closed.get(); }
        final boolean isFinishing() { return finishing; }

        private void close() {
            if (detach()) {
                emitter.complete();
            }
        }

        private boolean detach() {
            if (closed.compareAndSet(false, true)) {
                unregister();
                return true;
            }
            return false;
        }
    }

    private final class SessionClient extends Client {
        private final String key;
        private final Actor actor;
        private final ArrayBlockingQueue<PgNotifications.Signal> deltas = new ArrayBlockingQueue<>(QUEUE_SIZE);
        private long cursor;

        SessionClient(String key, Actor actor, long after, String traceId) {
            super(key, actor, traceId);
            this.key = key;
            this.actor = actor;
            cursor = after;
        }

        void offer(PgNotifications.Signal delta) {
            if (isClosed()) {
                return;
            }
            if (deltas.offer(delta)) {
                schedule();
            } else {
                finish();
            }
        }

        @Override
        void sendSnapshot(Refresh requested) throws IOException {
            if (requested == Refresh.CHANGED && views.owned(key, actor).headSeq() <= cursor) {
                return;
            }
            for (var row : views.snapshot(key, actor).events()) {
                var event = row.event();
                if (isClosed() || isFinishing()) {
                    return;
                }
                if (event.seq() > cursor) {
                    // 通用事件序列化隐藏受保护的明细，只允许由授权详情接口解密。
                    emitter.send(SseEmitter.event().name(LEDGER_EVENT).id(Long.toString(event.seq())).data(event));
                    cursor = event.seq();
                }
            }
        }

        @Override
        boolean sendNextDelta() throws IOException {
            var delta = deltas.poll();
            if (delta == null) {
                return false;
            }
            Delta frame;
            try {
                frame = textNotifications.decrypt(delta);
            } catch (AstraException | IllegalArgumentException invalid) {
                // 未通过认证的广播不能进入正文，也不能中断该客户端的持久事件补拉。
                LOG.warn("sseTextInvalid sessionKey={} rlzyId={} traceId={} failureType={}",
                        key, rlzyId, traceId, invalid.getClass().getSimpleName());
                return true;
            }
            emitter.send(SseEmitter.event().name(TEXT_EVENT).data(frame));
            return true;
        }

        @Override boolean hasDeltas() { return !deltas.isEmpty(); }

        @Override
        void unregister() {
            sessions.computeIfPresent(key, (ignored, subscribers) -> {
                subscribers.remove(this);
                return subscribers.isEmpty() ? null : subscribers;
            });
            deltas.clear();
        }
    }

    private final class ApprovalClient extends Client {
        private Integer lastCount;

        ApprovalClient(Actor actor, String traceId) {
            super("-", actor, traceId);
        }

        @Override
        void sendSnapshot(Refresh requested) throws IOException {
            int count = approvals.countPending(rlzyId);
            if (requested == Refresh.FORCE || lastCount == null || lastCount != count) {
                emitter.send(SseEmitter.event().name(APPROVAL_EVENT).data(new PendingApprovals(count)));
                lastCount = count;
            }
        }

        @Override void unregister() { approvers.remove(this); }
    }

    /** 已验收的正文片段，位置用于合并同一回复。只有 ledger 帧推进持久化游标。 */
    public record Delta(String text, long assistantSeq, int offset) {
    }

    /** 由已鉴权人员的当前审批投影计算的角标。 */
    public record PendingApprovals(int pendingApprovals) {
    }
}
