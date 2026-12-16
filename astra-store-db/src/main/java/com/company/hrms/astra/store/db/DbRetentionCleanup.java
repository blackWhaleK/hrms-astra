package com.company.hrms.astra.store.db;

import com.company.hrms.astra.store.db.mapper.RetentionMapper;
import org.springframework.dao.DataAccessException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.SQLException;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.Objects;
import java.util.function.Supplier;

/** GaussDB 保留期清理。可共享实例，调用方以分布式锁串行执行全库清理。 */
public final class DbRetentionCleanup {
    private static final String LOCK_NOT_AVAILABLE = "55P03";
    private static final Duration TABLE_BUDGET = Duration.ofMinutes(5);
    private static final int BATCH_TIMEOUT_SECONDS = 20;
    private static final int MAX_BATCH_SIZE = 1_000;

    private final RetentionMapper mapper;
    private final TransactionTemplate batchTransaction;

    public DbRetentionCleanup(RetentionMapper mapper, PlatformTransactionManager manager) {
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
        long mcp = purgeBatches(batchSize, () -> Batch.removed(mapper.deleteExpiredMcpAudit(cutoff, batchSize)));
        return new Result(sessions, blobs, audit, mcp);
    }

    private Batch deleteSessions(OffsetDateTime cutoff, int batchSize) {
        var sessionKeys = mapper.lockExpiredSessions(cutoff, batchSize);
        if (sessionKeys.isEmpty()) {
            return Batch.removed(0);
        }
        var keys = mapper.recheck(cutoff, sessionKeys);
        if (keys.isEmpty()) {
            return Batch.removed(0);
        }
        // 必须持有会话行锁直至所有子表和主表一起提交。任一删除失败均还原完整会话。
        mapper.deleteLeases(keys);
        mapper.deleteCommands(keys);
        mapper.deleteDecisions(keys);
        mapper.deleteRegisters(keys);
        mapper.deleteEvents(keys);
        int deleted = mapper.deleteExpiredSessions(keys);
        DbValues.require(deleted == keys.size(), "会话清理期间主表行数变化");
        return new Batch(sessionKeys.size(), deleted);
    }

    private long purgeBatches(int batchSize, Supplier<Batch> deleteBatch) {
        long removed = 0;
        long deadline = System.nanoTime() + TABLE_BUDGET.toNanos();
        // 每批提交后才推进，限制级联删除的持锁时间，也让失败任务能从已提交批次继续。
        while (!Thread.currentThread().isInterrupted() && System.nanoTime() - deadline < 0) {
            Batch batch;
            try {
                batch = Objects.requireNonNull(batchTransaction.execute(status -> deleteBatch.get()));
            } catch (DataAccessException failure) {
                if (!(failure.getCause() instanceof SQLException sql)
                        || !LOCK_NOT_AVAILABLE.equals(sql.getSQLState())) {
                    throw failure;
                }
                // NOWAIT 发生竞争时整批已回滚，留给下一次清理，不能阻塞业务写入。
                break;
            }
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
    public record Result(long sessions, long blobs, long auditLogs, long mcpAudits) {
    }
}
