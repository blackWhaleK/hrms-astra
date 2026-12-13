package com.company.hrms.astra.server.runtime;

import com.company.hrms.astra.loop.defaultloop.DefaultLoopDriver;
import com.company.hrms.astra.protocol.OpState;
import com.company.hrms.astra.server.identity.IdentityDirectory;
import com.company.hrms.astra.spi.loop.LoopContext;
import com.company.hrms.astra.spi.loop.StepOutcome;
import com.company.hrms.astra.store.db.DbWriterLeases;
import com.company.hrms.astra.store.db.WriterLease;
import com.company.hrms.astra.store.db.mapper.SessionMapper;
import com.company.hrms.astra.store.db.mapper.SessionMapper.Summary;
import com.company.hrms.astra.store.db.notify.DbNotifications;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.MeterBinder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.availability.AvailabilityChangeEvent;
import org.springframework.boot.availability.ReadinessState;
import org.springframework.context.SmartLifecycle;
import org.springframework.context.event.EventListener;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/** 有界会话调度器。GaussDB 租约保护驱动追加，待处理信号可从账本投影恢复。 */
@Component
public final class SessionRunner implements SmartLifecycle, MeterBinder {
    private static final Logger LOG = LoggerFactory.getLogger(SessionRunner.class);
    private static final int WORKERS = 4;
    private static final int QUEUE_SIZE = 64;
    private static final int MAX_ADVANCES = 24;
    private static final Duration SHUTDOWN_WAIT = Duration.ofSeconds(20);

    private final SessionMapper sessions;
    private final IdentityDirectory identities;
    private final SessionRuntimeFactory runtimes;
    private final DbWriterLeases leases;
    private final String holder;
    private final Duration ttl;
    private final Duration renewInterval;
    private final long recoveryIntervalMillis;
    private final ThreadPoolExecutor workers = new ThreadPoolExecutor(WORKERS, WORKERS, 0, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(QUEUE_SIZE));
    private final ScheduledThreadPoolExecutor timers = new ScheduledThreadPoolExecutor(2);
    private final ConcurrentHashMap<String, AtomicBoolean> scheduled = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, WriterLease> held = new ConcurrentHashMap<>();
    private volatile boolean running;

    public SessionRunner(SessionMapper sessions, IdentityDirectory identities, SessionRuntimeFactory runtimes,
                         DbWriterLeases leases, Environment environment) {
        this.sessions = sessions;
        this.identities = identities;
        this.runtimes = runtimes;
        this.leases = leases;
        String pod = environment.getProperty("astra.pod-name", "local-node");
        holder = pod.substring(0, Math.min(80, pod.length())) + "-" + UUID.randomUUID();
        ttl = Duration.ofSeconds(environment.getProperty("astra.runtime.lease-ttl-seconds", Long.class, 30L));
        renewInterval = Duration.ofSeconds(environment.getProperty("astra.runtime.lease-renew-interval-seconds", Long.class, 10L));
        if (renewInterval.isNegative() || renewInterval.isZero() || renewInterval.compareTo(ttl) >= 0) {
            throw new IllegalArgumentException("租约续期间隔须小于有效期");
        }
        recoveryIntervalMillis = environment.getProperty("astra.runtime.recovery-interval-ms", Long.class, 1_000L);
        if (recoveryIntervalMillis <= 0) {
            throw new IllegalArgumentException("恢复扫描间隔须为正数");
        }
        timers.setRemoveOnCancelPolicy(true);
    }

    @Override
    public boolean isAutoStartup() {
        return false;
    }

    @EventListener
    void startWhenReady(AvailabilityChangeEvent<ReadinessState> event) {
        // 启动覆盖自检完成前禁止回放已有会话，避免此节点在启动失败前发出业务写入。
        if (event.getState() == ReadinessState.ACCEPTING_TRAFFIC && !running) {
            start();
        }
    }

    @Override
    public void start() {
        running = true;
        timers.scheduleWithFixedDelay(this::recover, recoveryIntervalMillis, recoveryIntervalMillis, TimeUnit.MILLISECONDS);
    }

    @Override
    public void bindTo(MeterRegistry registry) {
        registry.gauge("astra.runner.active", workers, ThreadPoolExecutor::getActiveCount);
        registry.gauge("astra.runner.queued", workers, executor -> executor.getQueue().size());
        registry.gauge("astra.runner.leases", held, ConcurrentHashMap::size);
    }

    @EventListener
    void onListening(DbNotifications.Listening subscribed) {
        if (running) {
            timers.execute(this::recover);
        }
    }

    @EventListener
    void onNotification(DbNotifications.Signal signal) {
        if (signal.kind() == DbNotifications.Kind.WAKE) {
            wake(signal.sessionKey(), "-");
        }
    }

    public void wake(String sessionKey, String traceId) {
        if (!running) {
            return;
        }
        var task = new AtomicBoolean();
        var queued = scheduled.compute(sessionKey, (key, previous) -> {
            if (previous == null) {
                return task;
            }
            // 作答可能正好发生在本副本释放租约的窗口，当前任务返回后再检查一次。
            previous.set(true);
            return previous;
        });
        if (task != queued) {
            return;
        }
        try {
            workers.execute(() -> advance(sessionKey, traceId));
        } catch (RejectedExecutionException busy) {
            // 队列满时保留持久化 inbox，扫描器会在可用容量出现后补唤醒。
            scheduled.remove(sessionKey);
        }
    }

    private void recover() {
        if (!running) {
            return;
        }
        try {
            sessions.runnable(QUEUE_SIZE + WORKERS).forEach(session -> wake(session.sessionKey(), "-"));
        } catch (RuntimeException failure) {
            logFailure("-", "-", "-", failure);
        }
    }

    private void advance(String sessionKey, String traceId) {
        String rlzyId = "-";
        try {
            if (!running) {
                return;
            }
            var session = sessions.runnableByKey(sessionKey).orElse(null);
            if (session == null) {
                return;
            }
            rlzyId = session.ownerRlzyId();
            var identity = identities.find(rlzyId);
            if (identity.isEmpty()) {
                return;
            }
            var acquired = leases.tryAcquire(session.sessionKey(), holder, ttl);
            if (acquired.isPresent()) {
                drive(session, identity.get(), acquired.get(), traceId);
            }
        } catch (RuntimeException failure) {
            logFailure(sessionKey, rlzyId, traceId, failure);
        } finally {
            if (scheduled.remove(sessionKey).get()) {
                wake(sessionKey, traceId);
            }
        }
    }

    private void drive(Summary session, IdentityDirectory.Identity identity, WriterLease lease, String traceId) {
        held.put(session.sessionKey(), lease);
        var valid = new AtomicBoolean(true);
        try {
            var renewal = timers.scheduleWithFixedDelay(() -> {
                try {
                    valid.set(leases.renew(lease, ttl).isPresent());
                } catch (RuntimeException failure) {
                    valid.set(false);
                    logFailure(session.sessionKey(), session.ownerRlzyId(), traceId, failure);
                }
            }, renewInterval.toMillis(), renewInterval.toMillis(), TimeUnit.MILLISECONDS);
            try {
                driveSteps(runtimes.leased(session, identity, lease), valid);
            } finally {
                renewal.cancel(false);
            }
        } finally {
            release(lease);
        }
    }

    private void driveSteps(LoopContext context, AtomicBoolean valid) {
        var driver = new DefaultLoopDriver(context);
        for (int advance = 0; advance < MAX_ADVANCES && valid.get() && !Thread.currentThread().isInterrupted(); advance++) {
            // 排空期间只闭合本线程已经推进的步骤，后续步骤由存活副本从检查点接管。
            if (!running && (advance == 0 || !hasOpenStep(context))) {
                return;
            }
            var outcome = driver.advance();
            if (outcome == StepOutcome.IDLE || outcome == StepOutcome.PARKED) {
                return;
            }
        }
    }

    private static boolean hasOpenStep(LoopContext context) {
        return context.opState().filter(op -> op.phase().kind() != OpState.PhaseKind.CHECKPOINT).isPresent();
    }

    private void release(WriterLease lease) {
        if (held.remove(lease.sessionKey(), lease)) {
            try {
                leases.release(lease);
            } catch (RuntimeException failure) {
                logFailure(lease.sessionKey(), "-", "-", failure);
            }
        }
    }

    @Override
    public void stop() {
        running = false;
        workers.shutdown();
        try {
            if (!workers.awaitTermination(SHUTDOWN_WAIT.toMillis(), TimeUnit.MILLISECONDS)) {
                workers.shutdownNow();
            }
        } catch (InterruptedException interrupted) {
            workers.shutdownNow();
            Thread.currentThread().interrupt();
        } finally {
            timers.shutdownNow();
            held.values().forEach(this::release);
        }
    }

    @Override public boolean isRunning() { return running; }
    @Override public int getPhase() { return Integer.MAX_VALUE - 100; }

    private static void logFailure(String sessionKey, String rlzyId, String traceId, RuntimeException failure) {
        LOG.warn("sessionRunnerFailure sessionKey={} rlzyId={} traceId={} failureType={}",
                sessionKey, rlzyId, traceId, failure.getClass().getSimpleName());
    }
}
