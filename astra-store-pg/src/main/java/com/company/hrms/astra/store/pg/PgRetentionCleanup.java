package com.company.hrms.astra.store.pg;

import com.company.hrms.astra.store.pg.mapper.RetentionMapper;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.Objects;
import java.util.function.Supplier;

/** PostgreSQL 保留期清理。可共享实例，调用方以分布式锁串行执行全库清理。 */
public final class PgRetentionCleanup {
    private static final Duration TABLE_BUDGET = Duration.ofMinutes(5);
    private static final int BATCH_TIMEOUT_SECONDS = 20;
    private static final int MAX_BATCH_SIZE = 1_000;

    private final RetentionMapper mapper;
    private final TransactionTemplate batchTransaction;

    public PgRetentionCleanup(RetentionMapper mapper, PlatformTransactionManager manager) {
        this.mapper = mapper;
        batchTransaction = new TransactionTemplate(manager);
        batchTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        batchTransaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        batchTransaction.setTimeout(BATCH_TIMEOUT_SECONDS);
    }

    public Result purge(int retentionDays, int batchSize) {
        if (retentionDays <= 0 || batchSize <= 0 || batchSize > MAX_BATCH_SIZE) {
            throw new IllegalArgumentException("保留天数须为正数，清理批量须在 1 至 " + MAX_BATCH_SIZE + " 之间");
        }
        var cutoff = mapper.cutoff(retentionDays);
        long sessions = purgeBatches(batchSize, () -> deleteSessions(cutoff, batchSize));
        long blobs = purgeBatches(batchSize, () -> Batch.removed(mapper.deleteExpiredBlobs(cutoff, batchSize)));
        long audit = purgeBatches(batchSize, () -> Batch.removed(mapper.deleteExpiredAudit(cutoff, batchSize)));
        return new Result(sessions, blobs, audit);
    }

    private Batch deleteSessions(OffsetDateTime cutoff, int batchSize) {
        var sessionKeys = mapper.lockExpiredSessions(cutoff, batchSize);
        if (sessionKeys.isEmpty()) {
            return Batch.removed(0);
        }
        return new Batch(sessionKeys.size(), mapper.deleteExpiredSessions(cutoff, sessionKeys));
    }

    private long purgeBatches(int batchSize, Supplier<Batch> deleteBatch) {
        long removed = 0;
        long deadline = System.nanoTime() + TABLE_BUDGET.toNanos();
        // 每批提交后才推进，限制级联删除的持锁时间，也让失败任务能从已提交批次继续。
        while (!Thread.currentThread().isInterrupted() && System.nanoTime() - deadline < 0) {
            var batch = Objects.requireNonNull(batchTransaction.execute(status -> deleteBatch.get()));
            removed += batch.deleted();
            if (batch.selected() < batchSize) {
                break;
            }
        }
        return removed;
    }

    private record Batch(int selected, int deleted) {
        static Batch removed(int count) {
            return new Batch(count, count);
        }
    }

    /** 本轮已提交的清理数量，可用于日志和仅包含聚合值的运行指标。 */
    public record Result(long sessions, long blobs, long auditLogs) {
    }
}
