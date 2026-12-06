package com.company.hrms.astra.hr;

import com.company.hrms.astra.search.es7.Es7PolicySearchService;
import org.flywaydb.core.Flyway;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.autoconfigure.flyway.FlywayAutoConfiguration;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.MapPropertySource;

import java.util.Map;
import java.util.UUID;

final class HrTestDatabase implements AutoCloseable {
    private final PGSimpleDataSource source = new PGSimpleDataSource();
    private final Flyway flyway;

    HrTestDatabase() {
        var environment = System.getenv();
        String schema = "astra_hr_it_" + UUID.randomUUID().toString().replace("-", "");
        source.setUrl(environment.getOrDefault("ASTRA_PG_IT_URL", "jdbc:postgresql://localhost:5432/hrms_astra"));
        source.setUser(environment.getOrDefault("ASTRA_PG_IT_USER", "astra"));
        source.setPassword(environment.getOrDefault("ASTRA_PG_IT_PASSWORD", "astra_secret"));
        source.setCurrentSchema(schema);
        flyway = Flyway.configure().dataSource(source).schemas(schema).defaultSchema(schema)
                .locations("classpath:db/migration").cleanDisabled(false).load();
        try {
            flyway.migrate();
        } catch (RuntimeException failure) {
            try {
                flyway.clean();
            } catch (RuntimeException cleanupFailure) {
                failure.addSuppressed(cleanupFailure);
            }
            throw failure;
        }
    }

    AnnotationConfigApplicationContext open() {
        return open(null);
    }

    AnnotationConfigApplicationContext open(Es7PolicySearchService mockSearch) {
        var context = new AnnotationConfigApplicationContext();
        try {
            context.registerBean(PGSimpleDataSource.class, () -> source);
            if (mockSearch != null) {
                context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("hr-test", Map.of(
                        "astra.hrms.mode", "mock", "astra.hrms.base-url", "http://127.0.0.1:1",
                        "astra.hrms.allowed-hosts", "127.0.0.1", "spring.ai.openai.chat.options.model", "fixture-v1")));
                context.registerBean(Es7PolicySearchService.class, () -> mockSearch);
            }
            context.register(TestApplication.class);
            context.refresh();
            return context;
        } catch (RuntimeException | Error failure) {
            context.close();
            throw failure;
        }
    }

    @Override
    public void close() {
        flyway.clean();
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration(exclude = FlywayAutoConfiguration.class)
    static class TestApplication {
    }
}
