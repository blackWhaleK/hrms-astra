package com.company.hrms.astra.server.runtime;

import com.company.hrms.astra.store.db.DbRetentionCleanup;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import net.javacrumbs.shedlock.core.LockAssert;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 无本地任务状态的保留期入口，由 ShedLock 协调各副本的每日执行。 */
@Component
public class RetentionJob {
    private static final Logger LOG = LoggerFactory.getLogger(RetentionJob.class);
    private static final String LOCK_NAME = "astra-retention-cleanup";
    private static final int BATCH_SIZE = 200;

    private final DbRetentionCleanup cleanup;
    private final int retentionDays;
    private final Counter deletedSessions;
    private final Counter deletedBlobs;
    private final Counter deletedAudit;
    private final Counter deletedMcp;
    private final Timer duration;

    public RetentionJob(DbRetentionCleanup cleanup, MeterRegistry meters,
                        @Value("${astra.runtime.retention-days}") int retentionDays) {
        if (retentionDays <= 0) {
            throw new IllegalArgumentException("保留天数须为正数");
        }
        this.cleanup = cleanup;
        this.retentionDays = retentionDays;
        deletedSessions = meters.counter("astra.retention.deleted", "table", "sessions");
        deletedBlobs = meters.counter("astra.retention.deleted", "table", "content_blobs");
        deletedAudit = meters.counter("astra.retention.deleted", "table", "audit_logs");
        deletedMcp = meters.counter("astra.retention.deleted", "table", "mcp_call_audits");
        duration = meters.timer("astra.retention.duration");
    }

    @Scheduled(cron = "${astra.runtime.retention-cron}", zone = "${astra.runtime.retention-zone}")
    @SchedulerLock(name = LOCK_NAME, lockAtLeastFor = "PT1M")
    public void run() {
        LockAssert.assertLocked();
        var result = duration.record(() -> cleanup.purge(retentionDays, BATCH_SIZE));
        deletedSessions.increment(result.sessions());
        deletedBlobs.increment(result.blobs());
        deletedAudit.increment(result.auditLogs());
        deletedMcp.increment(result.mcpAudits());
        LOG.info("retentionCleanup sessionKey=- rlzyId=- traceId=- sessions={} contentBlobs={} auditLogs={} mcpAudits={}",
                result.sessions(), result.blobs(), result.auditLogs(), result.mcpAudits());
    }
}
