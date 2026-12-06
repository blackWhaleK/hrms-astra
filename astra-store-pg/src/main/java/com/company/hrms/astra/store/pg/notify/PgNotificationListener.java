package com.company.hrms.astra.store.pg.notify;

import com.company.hrms.astra.protocol.Sha256;
import org.postgresql.PGConnection;
import org.postgresql.ds.PGSimpleDataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.SmartLifecycle;
import org.springframework.core.io.ClassPathResource;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.concurrent.TimeUnit;

/** 每个服务副本使用一个独立的 PG 连接接收通知。监听线程只分发信号，不执行订阅者的数据库查询。 */
public final class PgNotificationListener implements SmartLifecycle {
    private static final Logger LOG = LoggerFactory.getLogger(PgNotificationListener.class);
    private static final int RECEIVE_MILLIS = 500;
    private static final int MIN_BACKOFF_MILLIS = 500;
    private static final int MAX_BACKOFF_MILLIS = 5_000;
    private static final int PROBE_SECONDS = 3;
    private static final int STOP_MILLIS = 4_000;
    private static final int CHANNEL_HASH_LENGTH = 48;
    private static final String LISTEN = listenTemplate();

    private final PGSimpleDataSource source;
    private final ApplicationEventPublisher events;
    private volatile boolean running;
    private volatile Connection connection;
    private Thread thread;

    public PgNotificationListener(PGSimpleDataSource source, ApplicationEventPublisher events) {
        this.source = source;
        this.events = events;
    }

    @Override
    public synchronized void start() {
        if (running || (thread != null && thread.isAlive())) {
            return;
        }
        running = true;
        thread = new Thread(this::listen, "astra-pg-listen");
        thread.setDaemon(true);
        thread.start();
    }

    private void listen() {
        int backoff = MIN_BACKOFF_MILLIS;
        while (running) {
            try (var opened = source.getConnection()) {
                connection = opened;
                if (!running) {
                    return;
                }
                register(opened);
                // 先提交 LISTEN 再触发补拉，提交与读取之间的新通知也会排入当前连接。
                emit(new PgNotifications.Listening());
                backoff = MIN_BACKOFF_MILLIS;
                receive(opened);
            } catch (SQLException | RuntimeException failure) {
                if (running) {
                    LOG.warn("pgListenDisconnected sessionKey=- rlzyId=- traceId=- failureType={}",
                            failure.getClass().getSimpleName());
                }
            } finally {
                connection = null;
            }
            if (!running || !pause(backoff)) {
                return;
            }
            backoff = Math.min(backoff * 2, MAX_BACKOFF_MILLIS);
        }
    }

    private static void register(Connection opened) throws SQLException {
        try (var statement = opened.createStatement()) {
            // 通道标识符不能参数绑定，仅允许由连接的 Schema 生成的固定十六进制串。
            statement.execute(LISTEN.formatted(schemaHash(opened.getSchema())));
        }
    }

    private void receive(Connection opened) throws SQLException {
        var pg = opened.unwrap(PGConnection.class);
        long probeAt = System.nanoTime() + TimeUnit.SECONDS.toNanos(PROBE_SECONDS);
        while (running) {
            for (var notification : pg.getNotifications(RECEIVE_MILLIS)) {
                try {
                    emit(PgNotifications.decode(notification.getParameter()));
                } catch (IOException | RuntimeException invalid) {
                    LOG.warn("pgNotificationInvalid sessionKey=- rlzyId=- traceId=- failureType={}",
                            invalid.getClass().getSimpleName());
                }
            }
            if (System.nanoTime() >= probeAt) {
                if (!opened.isValid(PROBE_SECONDS)) {
                    throw new SQLException("PostgreSQL 监听连接不可用");
                }
                probeAt = System.nanoTime() + TimeUnit.SECONDS.toNanos(PROBE_SECONDS);
            }
        }
    }

    private void emit(Object event) {
        try {
            events.publishEvent(event);
        } catch (RuntimeException failure) {
            LOG.warn("pgNotificationDispatchFailure sessionKey=- rlzyId=- traceId=- failureType={}",
                    failure.getClass().getSimpleName());
        }
    }

    private static boolean pause(int millis) {
        try {
            Thread.sleep(millis);
            return true;
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    @Override
    public synchronized void stop() {
        running = false;
        if (thread == null) {
            return;
        }
        thread.interrupt();
        var opened = connection;
        if (opened != null) {
            try {
                opened.abort(Runnable::run);
            } catch (SQLException failure) {
                LOG.warn("pgListenCloseFailure sessionKey=- rlzyId=- traceId=- failureType={}",
                        failure.getClass().getSimpleName());
            }
        }
        try {
            thread.join(STOP_MILLIS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    @Override public boolean isRunning() { return running; }
    @Override public int getPhase() { return Integer.MAX_VALUE - 110; }

    private static String schemaHash(String schema) {
        return Sha256.hex(schema.getBytes(StandardCharsets.UTF_8)).substring(0, CHANNEL_HASH_LENGTH);
    }

    private static String listenTemplate() {
        try (var input = new ClassPathResource("notify/listen.sql").getInputStream()) {
            return new String(input.readAllBytes(), StandardCharsets.UTF_8).strip();
        } catch (IOException cause) {
            throw new UncheckedIOException("无法读取 PostgreSQL 监听语句", cause);
        }
    }
}
