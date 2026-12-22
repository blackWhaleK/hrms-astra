package com.company.hrms.astra.server;

import com.company.hrms.astra.server.ServerIntegrationTest.Infrastructure;
import com.company.hrms.astra.server.runtime.RetentionJob;
import io.micrometer.core.instrument.MeterRegistry;
import net.javacrumbs.shedlock.core.LockConfiguration;
import com.company.hrms.astra.server.runtime.RetentionLockProvider;
import com.company.hrms.astra.store.db.mapper.RetentionMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.boot.SpringApplication;
import org.springframework.jdbc.core.simple.JdbcClient;

import javax.sql.DataSource;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class RetentionJobIntegrationTest {
    @Test
    @Timeout(60)
    void scheduledEntryHonorsTheSharedDatabaseLockAndConfiguredRetention() throws Exception {
        try (var resources = new Infrastructure(); var gateway = new MockOpenAiGateway()) {
            var args = new ArrayList<>(List.of(resources.arguments(gateway.url())));
            args.add("--astra.runtime.retention-days=30");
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
                } finally {
                    held.unlock();
                }

                job.run();
                assertThat(expiredAuditCount(jdbc)).isZero();
                assertThat(application.getBean(MeterRegistry.class).get("astra.retention.deleted")
                        .tag("table", "audit_logs").counter().count()).isEqualTo(1);
                assertThat(application.getBean(MeterRegistry.class).get("astra.retention.deleted")
                        .tag("table", "mcp_call_audits").counter().count()).isEqualTo(1);
                assertThat(rival.lock(lockConfiguration())).isEmpty();
            }
        }
    }

    private static LockConfiguration lockConfiguration() {
        return new LockConfiguration(Instant.now(), "astra-retention-cleanup", Duration.ofMinutes(2), Duration.ZERO);
    }

    private static int expiredAuditCount(JdbcClient jdbc) {
        return jdbc.sql("SELECT COUNT(*) FROM audit_logs WHERE target_id = 'expired'").query(Integer.class).single();
    }
}
