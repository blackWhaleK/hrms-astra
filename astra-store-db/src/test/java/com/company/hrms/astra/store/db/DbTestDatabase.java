package com.company.hrms.astra.store.db;

import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;

import java.util.UUID;

final class DbTestDatabase implements AutoCloseable {
    private static final String DEFAULT_URL = "jdbc:gaussdb://localhost:5432/hrms_astra";
    private static final String DEFAULT_USER = "astra";
    private static final String DEFAULT_PASSWORD = "Astra@2026";

    private final DriverManagerDataSource dataSource;
    private final String schema = "astra_it_" + UUID.randomUUID().toString().replace("-", "");
    private final AnnotationConfigApplicationContext context;

    DbTestDatabase() {
        dataSource = new DriverManagerDataSource();
        var environment = System.getenv();
        dataSource.setUrl(environment.getOrDefault("ASTRA_DB_IT_URL", DEFAULT_URL));
        dataSource.setUsername(environment.getOrDefault("ASTRA_DB_IT_USER", DEFAULT_USER));
        dataSource.setPassword(environment.getOrDefault("ASTRA_DB_IT_PASSWORD", DEFAULT_PASSWORD));
        jdbc().sql("CREATE SCHEMA " + schema).update();
        String url = dataSource.getUrl();
        dataSource.setUrl(url + (url.contains("?") ? "&" : "?") + "currentSchema=" + schema);
        try {
            if (!schema.equals(jdbc().sql("SELECT CURRENT_SCHEMA()").query(String.class).single())) {
                throw new IllegalStateException("测试连接未隔离到随机 schema");
            }
            context = startStoreContext();
        } catch (RuntimeException | Error failure) {
            try {
                dropSchema();
            } catch (RuntimeException cleanupFailure) {
                failure.addSuppressed(cleanupFailure);
            }
            throw failure;
        }
    }

    AnnotationConfigApplicationContext startStoreContext() {
        return startStoreContext(true);
    }

    AnnotationConfigApplicationContext startStoreContext(boolean initialize) {
        var storeContext = new AnnotationConfigApplicationContext();
        storeContext.getEnvironment().getPropertySources().addFirst(new org.springframework.core.env.MapPropertySource(
                "schema-test", java.util.Map.of("astra.db.init-schema", initialize)));
        try {
            storeContext.registerBean(DriverManagerDataSource.class, () -> dataSource);
            storeContext.register(TestApplication.class);
            storeContext.refresh();
            return storeContext;
        } catch (RuntimeException | Error failure) {
            storeContext.close();
            throw failure;
        }
    }

    DriverManagerDataSource dataSource() {
        return dataSource;
    }

    DbEventStore eventStore() {
        return context.getBean(DbEventStore.class);
    }

    DbWriterLeases writerLeases() {
        return context.getBean(DbWriterLeases.class);
    }

    DbContentBlobStore contentBlobs() {
        return context.getBean(DbContentBlobStore.class);
    }

    DbMockHrmsSeed mockSeed() {
        return context.getBean(DbMockHrmsSeed.class);
    }

    // 直接查验库内状态，也可注入故障来验证生产 Mapper 的恢复与回滚。
    JdbcClient jdbc() {
        return JdbcClient.create(dataSource);
    }

    private void dropSchema() {
        jdbc().sql("DROP SCHEMA " + schema + " CASCADE").update();
    }

    @Override
    public void close() {
        try {
            context.close();
        } finally {
            dropSchema();
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    static class TestApplication {
    }
}
