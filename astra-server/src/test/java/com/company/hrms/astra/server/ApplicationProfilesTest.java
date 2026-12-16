package com.company.hrms.astra.server;

import com.huawei.gaussdb.jdbc.Driver;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.config.ConfigDataEnvironmentPostProcessor;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;

import java.sql.SQLException;
import java.util.Map;
import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;

class ApplicationProfilesTest {
    private static final String INTRANET_URL = "jdbc:gaussdb://xxx.x.x.xx:8000/hrmsdb"
            + "?serverTimezone=Asia/Shanghai&useUnicode=true&characterEncoding=utf-8&useSSL=false";

    @Test
    void defaultsToLocalInfrastructureAndKeepsRuntimeSettings() {
        var env = load(Map.of());
        assertThat(env.getActiveProfiles()).containsExactly("local");
        assertThat(env.getProperty("spring.datasource.url")).isEqualTo("jdbc:gaussdb://localhost:5432/hrms_astra");
        assertThat(env.getProperty("spring.data.redis.database")).isEqualTo("0");
        assertThat(env.getProperty("astra.redis.channel-prefix")).isEqualTo("astra:notify");
        assertThat(env.getProperty("spring.elasticsearch.uris")).isEqualTo("http://localhost:9200");
        assertThat(env.getProperty("spring.elasticsearch.username")).isEmpty();
        assertThat(env.getProperty("astra.llm.default-provider")).isEqualTo("deepseek");
        assertThat(env.getProperty("server.shutdown")).isEqualTo("graceful");
        assertThat(env.getProperty("management.endpoint.health.group.readiness.include")).isEqualTo("readinessState,db");
        assertThat(env.getProperty("astra.runtime.retention-zone")).isEqualTo("Asia/Shanghai");
    }

    @Test
    void loadsIntranetDefaultsAndParsesTheCompleteUrlWithoutConnecting() throws SQLException {
        var env = load(Map.of("SPRING_PROFILES_ACTIVE", "intranet"));
        assertThat(env.getActiveProfiles()).containsExactly("intranet");
        assertThat(env.getProperty("spring.data.redis.host")).isEqualTo("xxx.x.x.xx");
        assertThat(env.getProperty("spring.data.redis.port")).isEqualTo("6379");
        assertThat(env.getProperty("spring.data.redis.database")).isEqualTo("11");
        assertThat(env.getProperty("astra.redis.channel-prefix")).isEqualTo("hrms:astra:notify");
        assertThat(env.getProperty("spring.elasticsearch.uris")).isEqualTo("http://xxx.x.x.xx:9200");
        assertThat(env.getProperty("spring.elasticsearch.username")).isEqualTo("elastic");
        assertThat(env.getProperty("astra.es7.retrieval-mode")).isEqualTo("bm25");
        assertThat(env.getProperty("astra.llm.default-provider")).isEqualTo("intranet");
        assertThat(env.getProperty("astra.llm.providers.intranet.chat-path")).isEqualTo("/xzgateway/api/v1/chat");
        assertThat(env.getProperty("spring.datasource.username")).isEqualTo("dbuser");
        assertThat(env.getProperty("spring.datasource.driver-class-name")).isEqualTo(Driver.class.getName());

        String url = env.getRequiredProperty("spring.datasource.url");
        assertThat(url).isEqualTo(INTRANET_URL);
        assertThat(new Driver().acceptsURL(url)).isTrue();
        Properties parsed = Driver.parseURL(url, new Properties());
        // 506 驱动保留扩展参数，useSSL 并不会转成驱动的 ssl 或 sslmode。
        assertThat(parsed).containsEntry("PGHOST", "xxx.x.x.xx").containsEntry("PGPORT", "8000")
                .containsEntry("PGDBNAME", "hrmsdb").containsEntry("serverTimezone", "Asia/Shanghai")
                .containsEntry("useUnicode", "true").containsEntry("characterEncoding", "utf-8")
                .containsEntry("useSSL", "false").doesNotContainKeys("ssl", "sslmode");
    }

    @Test
    void acceptsFullUrlAndLegacyModelOverridesInBothProfiles() {
        String url = "jdbc:gaussdb://localhost:9000/test?currentSchema=example&sslmode=disable";
        for (String profile : new String[]{"local", "intranet"}) {
            var env = load(Map.of("SPRING_PROFILES_ACTIVE", profile, "DB_HOST", "unused", "DB_URL", url,
                    "REDIS_DB", "5", "ASTRA_REDIS_CHANNEL_PREFIX", "test:notify",
                    "LLM_BASE_URL", "http://localhost:8999", "LLM_PRIMARY_MODEL", "chat-fixture",
                    "LLM_EMBEDDING_MODEL", "embedding-fixture"));
            assertThat(env.getProperty("spring.datasource.url")).isEqualTo(url);
            assertThat(env.getProperty("spring.data.redis.database")).isEqualTo("5");
            assertThat(env.getProperty("astra.redis.channel-prefix")).isEqualTo("test:notify");
            assertThat(env.getProperty("spring.ai.openai.base-url")).isEqualTo("http://localhost:8999");
            assertThat(env.getProperty("spring.ai.openai.chat.options.model")).isEqualTo("chat-fixture");
            assertThat(env.getProperty("spring.ai.openai.embedding.options.model")).isEqualTo("embedding-fixture");
        }
    }

    @Test
    void bothProfilesAcceptModelEnvironmentOverrides() {
        for (String profile : new String[]{"local", "intranet"}) {
            var env = load(Map.of("SPRING_PROFILES_ACTIVE", profile, "ASTRA_LLM_DEFAULT_PROVIDER", "intranet",
                    "DEEPSEEK_STREAMING_ENABLED", "false", "DEEPSEEK_TEMPERATURE", "0.4",
                    "XZ_LLM_SSL_SKIP_VERIFY", "false", "XZ_LLM_SUB_SERV_ID", "test-service",
                    "ASTRA_LLM_INTRANET_LABEL", "内部", "XZ_LLM_STREAMING_ENABLED", "false"));
            assertThat(env.getProperty("astra.llm.default-provider")).isEqualTo("intranet");
            var root = "astra.llm.providers.";
            assertThat(env.getProperty(root + "deepseek.streaming-enabled")).isEqualTo("false");
            assertThat(env.getProperty(root + "deepseek.temperature")).isEqualTo("0.4");
            assertThat(env.getProperty(root + "intranet.label")).isEqualTo("内部");
            assertThat(env.getProperty(root + "intranet.streaming-enabled")).isEqualTo("false");
            assertThat(env.getProperty(root + "intranet.ssl-skip-verify")).isEqualTo("false");
            assertThat(env.getProperty(root + "intranet.headers.sub-serv-id")).isEqualTo("test-service");
        }
    }

    static ConfigurableEnvironment load(Map<String, Object> overrides) {
        // 仅装载打包资源，隔离开发机上的环境变量，避免向内网发起连接。
        var env = new StandardEnvironment();
        var sources = env.getPropertySources();
        sources.remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
        sources.remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME);
        sources.addFirst(new MapPropertySource("overrides", overrides));
        ConfigDataEnvironmentPostProcessor.applyTo(env);
        return env;
    }
}
