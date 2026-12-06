package com.company.hrms.astra.store.pg;

import org.flywaydb.core.Flyway;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.autoconfigure.flyway.FlywayAutoConfiguration;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;

import java.util.UUID;

final class PgTestDatabase implements AutoCloseable {
    private static final String DEFAULT_URL = "jdbc:postgresql://localhost:5432/hrms_astra";
    private static final String DEFAULT_USER = "astra";
    private static final String DEFAULT_PASSWORD = "astra_secret";

    private final PGSimpleDataSource dataSource;
    private final Flyway flyway;
    private final AnnotationConfigApplicationContext context;

    PgTestDatabase() {
        String schema = "astra_it_" + UUID.randomUUID().toString().replace("-", "");
        dataSource = new PGSimpleDataSource();
        var environment = System.getenv();
        dataSource.setUrl(environment.getOrDefault("ASTRA_PG_IT_URL", DEFAULT_URL));
        dataSource.setUser(environment.getOrDefault("ASTRA_PG_IT_USER", DEFAULT_USER));
        dataSource.setPassword(environment.getOrDefault("ASTRA_PG_IT_PASSWORD", DEFAULT_PASSWORD));
        dataSource.setCurrentSchema(schema);
        flyway = Flyway.configure().dataSource(dataSource).schemas(schema).defaultSchema(schema)
                .locations("classpath:db/migration").cleanDisabled(false).load();
        flyway.migrate();
        try {
            context = startStoreContext();
        } catch (RuntimeException | Error failure) {
            try {
                flyway.clean();
            } catch (RuntimeException cleanupFailure) {
                failure.addSuppressed(cleanupFailure);
            }
            throw failure;
        }
    }

    AnnotationConfigApplicationContext startStoreContext() {
        var storeContext = new AnnotationConfigApplicationContext();
        try {
            storeContext.registerBean(PGSimpleDataSource.class, () -> dataSource);
            storeContext.register(TestApplication.class);
            storeContext.refresh();
            return storeContext;
        } catch (RuntimeException | Error failure) {
            storeContext.close();
            throw failure;
        }
    }

    PgEventStore eventStore() {
        return context.getBean(PgEventStore.class);
    }

    PgWriterLeases writerLeases() {
        return context.getBean(PgWriterLeases.class);
    }

    PgContentBlobStore contentBlobs() {
        return context.getBean(PgContentBlobStore.class);
    }

    // 直接查验库内状态，也可注入故障来验证生产 Mapper 的恢复与回滚。
    JdbcClient jdbc() {
        return JdbcClient.create(dataSource);
    }

    Flyway flyway() {
        return flyway;
    }

    @Override
    public void close() {
        // Flyway 只清理此测试创建的独立随机 schema。
        try {
            context.close();
        } finally {
            flyway.clean();
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration(exclude = FlywayAutoConfiguration.class)
    static class TestApplication {
    }
}
