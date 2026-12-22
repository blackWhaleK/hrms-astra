package com.company.hrms.astra.store.db;

import com.company.hrms.astra.store.db.approval.DbApprovalStore;
import com.company.hrms.astra.store.db.mapper.ApprovalMapper;
import com.company.hrms.astra.store.db.mapper.ContentBlobMapper;
import com.company.hrms.astra.store.db.mapper.ExtensionCatalogMapper;
import com.company.hrms.astra.store.db.mapper.McpMapper;
import com.company.hrms.astra.store.db.mapper.MockHrmsDataMapper;
import com.company.hrms.astra.store.db.mapper.MockHrmsOrganizationMapper;
import com.company.hrms.astra.store.db.mapper.PolicyDocumentMapper;
import com.company.hrms.astra.store.db.mapper.RetentionMapper;
import com.company.hrms.astra.store.db.mapper.SessionMapper;
import com.company.hrms.astra.store.db.mapper.WriterLeaseMapper;
import com.company.hrms.astra.store.db.notify.DbNotifications;
import com.company.hrms.astra.store.db.typehandler.IsoDateTypeHandler;
import javax.sql.DataSource;
import org.apache.ibatis.annotations.Mapper;
import org.mybatis.spring.SqlSessionTemplate;
import org.mybatis.spring.annotation.MapperScan;
import org.mybatis.spring.boot.autoconfigure.MybatisAutoConfiguration;
import org.mybatis.spring.boot.autoconfigure.MybatisProperties;
import org.mybatis.spring.boot.autoconfigure.SqlSessionFactoryBeanCustomizer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnSingleCandidate;
import org.springframework.boot.autoconfigure.jdbc.DataSourceTransactionManagerAutoConfiguration;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.ApplicationListener;
import org.springframework.context.annotation.Bean;
import org.springframework.core.Ordered;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.ResourcePatternResolver;
import org.springframework.jdbc.datasource.init.DataSourceInitializer;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.transaction.PlatformTransactionManager;

import java.io.IOException;

/** 将 GaussDB 存储接入 Spring Boot 提供的 MyBatis 会话和事务管理。 */
@AutoConfiguration(after = DataSourceTransactionManagerAutoConfiguration.class, before = MybatisAutoConfiguration.class)
@ConditionalOnSingleCandidate(DataSource.class)
@MapperScan(basePackageClasses = SessionMapper.class, annotationClass = Mapper.class)
public class DbStoreAutoConfiguration {
    private static final String MAPPER_LOCATIONS = "classpath*:mapper/*.xml";

    @Bean
    @ConditionalOnProperty(prefix = "astra.db", name = "init-schema", havingValue = "true", matchIfMissing = true)
    DataSourceInitializer astraSchemaInitializer(DataSource dataSource) {
        // 建表在所有启动 Runner 之前完成，关闭开关后仅使用 DBA 已部署的表。
        var initializer = new DataSourceInitializer();
        initializer.setDataSource(dataSource);
        initializer.setDatabasePopulator(new ResourceDatabasePopulator(
                // v1.4 存量表须先补齐场景列，基线脚本才能创建场景审计索引。
                new ClassPathResource("schema/upgrade-mcp-v1.4-to-v1.5.sql"),
                new ClassPathResource("schema/astra-schema.sql"),
                new ClassPathResource("schema/mock-hrms-schema.sql")));
        return initializer;
    }

    @Bean
    IsoDateTypeHandler isoDateTypeHandler() {
        return new IsoDateTypeHandler();
    }

    @Bean
    SqlSessionFactoryBeanCustomizer dbMapperLocations(MybatisProperties properties, ResourcePatternResolver resources) {
        return factory -> {
            if (properties.getMapperLocations() == null) {
                factory.setMapperLocations(resolveMappers(resources));
            }
        };
    }

    @Bean
    DbEventStore dbEventStore(SqlSessionTemplate sqlSession, PlatformTransactionManager manager, DbNotifications signals) {
        return new DbEventStore(sqlSession, manager, signals);
    }

    @Bean
    DbContentBlobStore dbContentBlobStore(ContentBlobMapper mapper, PlatformTransactionManager manager) {
        return new DbContentBlobStore(mapper, manager);
    }

    @Bean
    DbRetentionCleanup dbRetentionCleanup(RetentionMapper mapper, PlatformTransactionManager manager) {
        return new DbRetentionCleanup(mapper, manager);
    }

    @Bean
    DbWriterLeases dbWriterLeases(SessionMapper sessions, WriterLeaseMapper leases, PlatformTransactionManager manager,
                                  DbNotifications notifications) {
        return new DbWriterLeases(sessions, leases, manager, notifications);
    }

    @Bean
    DbMockHrmsSeed dbMockHrmsSeed(MockHrmsOrganizationMapper organization, MockHrmsDataMapper data,
                                DbApprovalStore approvals) {
        return new DbMockHrmsSeed(organization, data, approvals);
    }

    @Bean
    DbPolicyDocuments dbPolicyDocuments(PolicyDocumentMapper documents, PlatformTransactionManager manager) {
        return new DbPolicyDocuments(documents, manager);
    }

    @Bean
    DbNotifications dbNotifications(ApplicationEventPublisher publisher) {
        return new DbNotifications(publisher);
    }

    @Bean
    DbMcpCatalog dbMcpCatalog(McpMapper mapper, ExtensionCatalogMapper extensions, ApprovalMapper approvals,
                              @Value("${astra.mcp.endpoint:/mcp}") String endpoint) {
        return new DbMcpCatalog(mapper, extensions, approvals, endpoint);
    }

    @Bean
    DbApprovalStore dbApprovalStore(ApprovalMapper approvals, PlatformTransactionManager manager,
                                    DbNotifications notifications) {
        return new DbApprovalStore(approvals, manager, notifications);
    }

    @Bean
    DbExtensionCatalog dbExtensionCatalog(ExtensionCatalogMapper catalog, PlatformTransactionManager manager,
                                          DbApprovalStore approvals) {
        return new DbExtensionCatalog(catalog, manager, approvals);
    }

    @Bean
    @ConditionalOnProperty(prefix = "astra.hrms", name = "mode", havingValue = "mock")
    ApplicationRunner mockHrmsSeedRunner(DbMockHrmsSeed seed) {
        return new MockSeedRunner(seed);
    }

    @Bean
    ApplicationListener<ApplicationReadyEvent> approvalStartupCheck(DbApprovalStore approvals) {
        // Boot 在全部 Runner 完成后发布此事件，校验通过才会宣告接受流量。
        return new ApplicationListener<ApplicationReadyEvent>() {
            @Override
            public void onApplicationEvent(ApplicationReadyEvent event) {
                approvals.verifyConfiguration();
            }
        };
    }

    private record MockSeedRunner(DbMockHrmsSeed seed) implements ApplicationRunner, Ordered {
        @Override
        public int getOrder() {
            return Ordered.HIGHEST_PRECEDENCE;
        }

        @Override
        public void run(ApplicationArguments arguments) {
            seed.initialize();
        }
    }

    private static Resource[] resolveMappers(ResourcePatternResolver resources) {
        try {
            return resources.getResources(MAPPER_LOCATIONS);
        } catch (IOException cause) {
            throw new IllegalStateException("无法加载 GaussDB Mapper XML", cause);
        }
    }
}
