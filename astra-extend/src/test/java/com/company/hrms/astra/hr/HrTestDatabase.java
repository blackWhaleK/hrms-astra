package com.company.hrms.astra.hr;

import com.company.hrms.astra.hr.config.HrRuntimeAutoConfiguration;
import com.company.hrms.astra.search.es7.Es7PolicySearchService;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.MapPropertySource;

import org.springframework.jdbc.core.simple.JdbcClient;

import java.util.Map;
import java.util.UUID;

final class HrTestDatabase implements AutoCloseable {
    private final DriverManagerDataSource source = new DriverManagerDataSource();
    private final String schema = "astra_hr_it_" + UUID.randomUUID().toString().replace("-", "");

    HrTestDatabase() {
        var environment = System.getenv();
        source.setUrl(environment.getOrDefault("ASTRA_DB_IT_URL", "jdbc:gaussdb://localhost:5432/hrms_astra"));
        source.setUsername(environment.getOrDefault("ASTRA_DB_IT_USER", "astra"));
        source.setPassword(environment.getOrDefault("ASTRA_DB_IT_PASSWORD", "Astra@2026"));
        JdbcClient.create(source).sql("CREATE SCHEMA " + schema).update();
        String url = source.getUrl();
        source.setUrl(url + (url.contains("?") ? "&" : "?") + "currentSchema=" + schema);
    }

    AnnotationConfigApplicationContext open() {
        return open(null);
    }

    AnnotationConfigApplicationContext open(Es7PolicySearchService mockSearch) {
        return open(mockSearch, null);
    }

    AnnotationConfigApplicationContext open(Es7PolicySearchService mockSearch, java.nio.file.Path workspace) {
        var context = new AnnotationConfigApplicationContext();
        if (workspace != null) {
            context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("workspace-test",
                    Map.of("astra.workspace.root", workspace.toString())));
        }
        try {
            context.registerBean(DriverManagerDataSource.class, () -> source);
            if (mockSearch != null) {
                context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("hr-test", Map.of(
                        "astra.hrms.mode", "mock", "astra.hrms.base-url", "http://127.0.0.1:1",
                        "astra.hrms.allowed-hosts", "127.0.0.1", "spring.ai.openai.chat.options.model", "fixture-v1")));
                context.registerBean(Es7PolicySearchService.class, () -> mockSearch);
            } else {
                // 仅测试数据库时不启动制度索引，避免意外读写默认业务别名。
                context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("db-only",
                        Map.of("spring.autoconfigure.exclude", HrRuntimeAutoConfiguration.class.getName())));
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
        JdbcClient.create(source).sql("DROP SCHEMA " + schema + " CASCADE").update();
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    static class TestApplication {
    }
}
