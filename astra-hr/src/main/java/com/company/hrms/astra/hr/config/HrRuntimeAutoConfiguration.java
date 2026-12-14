package com.company.hrms.astra.hr.config;

import com.company.hrms.astra.core.RevisionPinResolver;
import com.company.hrms.astra.hr.http.DeclarativeHttpToolExecutor;
import com.company.hrms.astra.hr.plugin.HrAttendancePlugin;
import com.company.hrms.astra.hr.plugin.HrPayrollPlugin;
import com.company.hrms.astra.hr.plugin.HrPolicyPlugin;
import com.company.hrms.astra.hr.plugin.HrProfilePlugin;
import com.company.hrms.astra.hr.policy.PolicyIndexSynchronizer;
import com.company.hrms.astra.hr.revision.HrDefaultAgents;
import com.company.hrms.astra.hr.revision.HrExtensionCatalog;
import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.protocol.ErrorCode;
import com.company.hrms.astra.search.es7.Es7IndexSettings;
import com.company.hrms.astra.search.es7.Es7PolicySearchService;
import com.company.hrms.astra.search.es7.Es7RetrievalMode;
import com.company.hrms.astra.search.es7.Es7VectorStore;
import com.company.hrms.astra.spi.hrms.HrmsGateway;
import com.company.hrms.astra.spi.model.EmbeddingAdapter;
import com.company.hrms.astra.spi.plugin.AstraPlugin;
import com.company.hrms.astra.store.db.DbExtensionCatalog;
import com.company.hrms.astra.store.db.DbPolicyDocuments;
import com.company.hrms.astra.store.db.DbStoreAutoConfiguration;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;
import org.springframework.data.elasticsearch.core.ElasticsearchOperations;

import java.net.URI;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;

/** 将 HR 插件、版本目录和搜索适配器装入 Spring，内核只接收版本查询端口。 */
@AutoConfiguration(after = {DbStoreAutoConfiguration.class, HrGatewayAutoConfiguration.class},
        afterName = "com.company.hrms.astra.model.springai.SpringAiAdapterAutoConfiguration")
public class HrRuntimeAutoConfiguration {
    private static final String DEFAULT_MODEL = "qwen2.5-72b-instruct";
    private static final int DEFAULT_EMBEDDING_DIMENSIONS = 1024;
    private static final int DEFAULT_HTTP_TIMEOUT_MS = 10_000;

    @Bean
    @ConditionalOnMissingBean(Es7PolicySearchService.class)
    Es7PolicySearchService hrPolicySearch(ObjectProvider<EmbeddingAdapter> embeddings, Environment environment,
                                           ElasticsearchOperations operations) {
        var mode = Es7RetrievalMode.parse(environment.getProperty(Es7RetrievalMode.PROPERTY));
        String alias = environment.getProperty("astra.es7.index-alias", Es7IndexSettings.DEFAULT_ALIAS);
        int dimensions = environment.getProperty("astra.es7.embedding-dims", Integer.class, DEFAULT_EMBEDDING_DIMENSIONS);
        var settings = new Es7IndexSettings(alias, dimensions);
        // 只有混合检索才解析向量端口，避免纯文本环境触发延迟初始化的外部客户端。
        if (mode == Es7RetrievalMode.BM25) {
            return new Es7PolicySearchService(new Es7VectorStore(operations, settings));
        }
        var adapter = embeddings.getIfAvailable();
        if (adapter == null) {
            throw new AstraException(ErrorCode.E_SEAM_MISSING,
                    "astra.es7.retrieval-mode=hybrid 需要可用的 EmbeddingAdapter，请配置向量模型或切换为 bm25");
        }
        return new Es7PolicySearchService(new Es7VectorStore(operations, settings), adapter);
    }

    @Bean
    @ConditionalOnBean(HrmsGateway.class)
    HrProfilePlugin hrProfilePlugin(HrmsGateway gateway) {
        return new HrProfilePlugin(gateway);
    }

    @Bean
    @ConditionalOnBean(HrmsGateway.class)
    HrAttendancePlugin hrAttendancePlugin(HrmsGateway gateway) {
        return new HrAttendancePlugin(gateway);
    }

    @Bean
    @ConditionalOnBean(HrmsGateway.class)
    HrPayrollPlugin hrPayrollPlugin(HrmsGateway gateway) {
        return new HrPayrollPlugin(gateway);
    }

    @Bean
    @ConditionalOnBean({Es7PolicySearchService.class, DbPolicyDocuments.class})
    HrPolicyPlugin hrPolicyPlugin(Es7PolicySearchService search, DbPolicyDocuments documents) {
        return new HrPolicyPlugin(search, documents);
    }

    @Bean
    @ConditionalOnBean({Es7PolicySearchService.class, DbPolicyDocuments.class})
    PolicyIndexSynchronizer hrPolicyIndexSynchronizer(DbPolicyDocuments documents, Es7PolicySearchService search) {
        return new PolicyIndexSynchronizer(documents, search);
    }

    @Bean
    @ConditionalOnBean(PolicyIndexSynchronizer.class)
    @ConditionalOnProperty(prefix = "astra.hrms", name = "mode", havingValue = "mock")
    ApplicationRunner hrPolicySeedRunner(PolicyIndexSynchronizer policies) {
        return arguments -> policies.initializeMockPolicies();
    }

    @Bean
    @ConditionalOnProperty(prefix = "astra.hrms", name = "base-url")
    @ConditionalOnMissingBean(DeclarativeHttpToolExecutor.class)
    DeclarativeHttpToolExecutor hrDeclarativeExecutor(Environment environment) {
        var base = URI.create(environment.getRequiredProperty("astra.hrms.base-url"));
        String hosts = environment.getProperty("astra.hrms.allowed-hosts",
                environment.getProperty("HRMS_ALLOWED_HOSTS", ""));
        var allowed = Arrays.stream(hosts.split(",")).map(String::strip).filter(host -> !host.isEmpty())
                .collect(Collectors.toUnmodifiableSet());
        int timeout = environment.getProperty("astra.hrms.timeout-ms", Integer.class, DEFAULT_HTTP_TIMEOUT_MS);
        var testPrefixes = Arrays.stream(environment.getProperty("astra.hrms.test-path-prefixes", "").split(","))
                .map(String::strip).filter(prefix -> !prefix.isEmpty()).toList();
        return new DeclarativeHttpToolExecutor(base, allowed, Duration.ofMillis(timeout), testPrefixes);
    }

    @Bean
    @ConditionalOnBean(DbExtensionCatalog.class)
    HrExtensionCatalog hrExtensionCatalog(DbExtensionCatalog store, List<AstraPlugin> plugins,
                                           ObjectProvider<DeclarativeHttpToolExecutor> executor) {
        return new HrExtensionCatalog(store, plugins, executor.getIfAvailable());
    }

    @Bean
    @ConditionalOnBean(HrExtensionCatalog.class)
    @ConditionalOnMissingBean(RevisionPinResolver.class)
    RevisionPinResolver hrRevisionPinResolver(HrExtensionCatalog catalog) {
        return new RevisionPinResolver(catalog);
    }

    @Bean
    @ConditionalOnBean({HrExtensionCatalog.class, HrProfilePlugin.class, HrAttendancePlugin.class, HrPayrollPlugin.class,
            HrPolicyPlugin.class})
    HrDefaultAgents hrDefaultAgents(HrExtensionCatalog catalog) {
        return new HrDefaultAgents(catalog);
    }

    @Bean
    @ConditionalOnBean(HrDefaultAgents.class)
    ApplicationRunner hrAgentSeedRunner(HrDefaultAgents defaults, Environment environment) {
        String model = environment.getProperty("spring.ai.openai.chat.options.model",
                environment.getProperty("LLM_PRIMARY_MODEL", DEFAULT_MODEL));
        boolean mock = "mock".equals(environment.getProperty("astra.hrms.mode"));
        return arguments -> defaults.initialize(model, mock);
    }
}
