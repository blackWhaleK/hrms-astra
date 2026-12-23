package com.company.hrms.astra.server;

import com.company.hrms.astra.server.ServerIntegrationTest.Infrastructure;
import com.company.hrms.astra.server.runtime.RetentionJob;
import io.micrometer.core.instrument.MeterRegistry;
import net.javacrumbs.shedlock.core.LockConfiguration;
import com.company.hrms.astra.server.runtime.RetentionLockProvider;
import com.company.hrms.astra.store.db.mapper.RetentionMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.SpringApplication;
import org.springframework.jdbc.core.simple.JdbcClient;

import javax.sql.DataSource;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class RetentionJobIntegrationTest {
    @TempDir Path temp;

    @Test
    @Timeout(60)
    void scheduledEntryHonorsTheSharedDatabaseLockAndConfiguredRetention() throws Exception {
        try (var resources = new Infrastructure(); var gateway = new MockOpenAiGateway()) {
            var args = new ArrayList<>(List.of(resources.arguments(gateway.url())));
            args.add("--astra.runtime.retention-days=30");
            Path root = temp.resolve("workspace");
            args.add("--astra.workspace.root=" + root);
            Path home = root.resolve("RL000001");
            Path expired = aged(home, "uploads/old/deep/report.txt", Duration.ofDays(31));
            Path recent = aged(home, "outputs/current.txt", Duration.ofDays(29));
            Path orphan = aged(home, "outputs/.orphan.tmp", Duration.ofHours(25));
            Path working = aged(home, "outputs/.working.tmp", Duration.ofHours(23));
            Path marker = aged(home, ".astra/effects/old.json", Duration.ofDays(91));
            Path active = aged(home, ".astra/effects/active.json", Duration.ofDays(89));
            Path staged = aged(home, "outputs/.pending.txt.abc.tmp", Duration.ofDays(2));
            Files.writeString(home.resolve(".astra/effects/abc.json"), "{\"targetPath\":\"outputs/pending.txt\"}");
            String oldSlot = ".trash/" + Instant.now().minus(Duration.ofDays(8)).toEpochMilli() + "_old";
            Path trashed = aged(home, oldSlot + "/nested/expired.txt", Duration.ZERO);
            Path justDeleted = aged(home, ".trash/" + System.currentTimeMillis() + "_new/keep.txt", Duration.ofDays(100));
            Path outside = aged(temp, "outside/keep.txt", Duration.ofDays(100));
            Files.createSymbolicLink(home.resolve("uploads/link"), outside.getParent());
            Files.createSymbolicLink(root.resolve("RL000002"), outside.getParent());
            // 隔离一个损坏的用户目录，不能影响已提交的数据库清理和其他用户的巡检。
            Files.createDirectories(root.resolve("RL000003"));
            Files.createSymbolicLink(root.resolve("RL000003/.astra"), outside.getParent());
            try (var application = SpringApplication.run(AstraServerApplication.class, args.toArray(String[]::new))) {
                var dataSource = application.getBean(DataSource.class);
                var jdbc = JdbcClient.create(dataSource);
                jdbc.sql("""
                        INSERT INTO audit_logs (actor_rlzy_id, action, target_type, target_id, detail, created_at)
                        VALUES ('RL000001', 'FIXTURE', 'test', 'expired', '{}', NOW() - INTERVAL '40 days')
                        """).update();

                jdbc.sql("""
                        INSERT INTO mcp_call_audits (trace_id, agent_id, rlzy_id, tool_name, read_only, outcome, created_at)
                        VALUES ('test', 'hr-self-service', 'RL000001', 'hr_my_profile', TRUE, 'SUCCESS', NOW() - INTERVAL '40 days')
                        """).update();
                var rival = new RetentionLockProvider(application.getBean(RetentionMapper.class), "rival");
                var job = application.getBean(RetentionJob.class);
                var held = rival.lock(lockConfiguration()).orElseThrow();
                try {
                    job.run();
                    assertThat(expiredAuditCount(jdbc)).isEqualTo(1);
                    assertThat(expired).exists();
                } finally {
                    held.unlock();
                }

                job.run();
                assertThat(expiredAuditCount(jdbc)).isZero();
                for (Path deleted : List.of(expired, home.resolve("uploads/old"), orphan, marker, trashed, home.resolve(oldSlot))) {
                    assertThat(deleted).doesNotExist();
                }
                for (Path kept : List.of(recent, working, active, staged, justDeleted, outside, home.resolve("uploads"),
                        home.resolve(".astra/write.lock"), home.resolve(".trash"))) {
                    assertThat(kept).exists();
                }
                assertThat(application.getBean(MeterRegistry.class).get("astra.retention.deleted")
                        .tag("table", "audit_logs").counter().count()).isEqualTo(1);
                assertThat(application.getBean(MeterRegistry.class).get("astra.retention.deleted")
                        .tag("table", "mcp_call_audits").counter().count()).isEqualTo(1);
                assertThat(rival.lock(lockConfiguration())).isEmpty();
            }
        }
    }

    private static Path aged(Path home, String name, Duration age) throws Exception {
        var path = home.resolve(name);
        Files.createDirectories(path.getParent());
        Files.createFile(path);
        return Files.setLastModifiedTime(path, FileTime.from(Instant.now().minus(age)));
    }

    private static LockConfiguration lockConfiguration() {
        return new LockConfiguration(Instant.now(), "astra-retention-cleanup", Duration.ofMinutes(2), Duration.ZERO);
    }

    private static int expiredAuditCount(JdbcClient jdbc) {
        return jdbc.sql("SELECT COUNT(*) FROM audit_logs WHERE target_id = 'expired'").query(Integer.class).single();
    }
}
