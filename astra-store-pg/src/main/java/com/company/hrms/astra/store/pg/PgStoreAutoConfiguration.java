package com.company.hrms.astra.store.pg;

import com.company.hrms.astra.store.pg.approval.PgApprovalStore;
import com.company.hrms.astra.store.pg.mapper.ApprovalMapper;
import com.company.hrms.astra.store.pg.mapper.ContentBlobMapper;
import com.company.hrms.astra.store.pg.mapper.ExtensionCatalogMapper;
import com.company.hrms.astra.store.pg.mapper.MockHrmsDataMapper;
import com.company.hrms.astra.store.pg.mapper.MockHrmsOrganizationMapper;
import com.company.hrms.astra.store.pg.mapper.PolicyDocumentMapper;
import com.company.hrms.astra.store.pg.mapper.NotificationMapper;
import com.company.hrms.astra.store.pg.mapper.RetentionMapper;
import com.company.hrms.astra.store.pg.notify.PgNotifications;
import com.company.hrms.astra.store.pg.mapper.SessionMapper;
import com.company.hrms.astra.store.pg.mapper.WriterLeaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.mybatis.spring.SqlSessionTemplate;
import org.mybatis.spring.annotation.MapperScan;
import org.mybatis.spring.boot.autoconfigure.MybatisAutoConfiguration;
import org.mybatis.spring.boot.autoconfigure.MybatisProperties;
import org.mybatis.spring.boot.autoconfigure.SqlSessionFactoryBeanCustomizer;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnSingleCandidate;
import org.springframework.boot.autoconfigure.jdbc.DataSourceTransactionManagerAutoConfiguration;
import org.springframework.context.ApplicationListener;
import org.springframework.context.annotation.Bean;
import org.springframework.core.Ordered;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.ResourcePatternResolver;
import org.springframework.transaction.PlatformTransactionManager;

import javax.sql.DataSource;
import java.io.IOException;

/** 将 PostgreSQL 存储接入 Spring Boot 提供的 MyBatis 会话和事务管理。 */
@AutoConfiguration(after = DataSourceTransactionManagerAutoConfiguration.class, before = MybatisAutoConfiguration.class)
@ConditionalOnSingleCandidate(DataSource.class)
@MapperScan(basePackageClasses = SessionMapper.class, annotationClass = Mapper.class)
public class PgStoreAutoConfiguration {
    private static final String MAPPER_LOCATIONS = "classpath*:mapper/*.xml";

    @Bean
    SqlSessionFactoryBeanCustomizer pgMapperLocations(MybatisProperties properties, ResourcePatternResolver resources) {
        return factory -> {
            if (properties.getMapperLocations() == null) {
                factory.setMapperLocations(resolveMappers(resources));
            }
        };
    }

    @Bean
    PgEventStore pgEventStore(SqlSessionTemplate sqlSession, PlatformTransactionManager manager) {
        return new PgEventStore(sqlSession, manager);
    }

    @Bean
    PgContentBlobStore pgContentBlobStore(ContentBlobMapper mapper) {
        return new PgContentBlobStore(mapper);
    }

    @Bean
    PgRetentionCleanup pgRetentionCleanup(RetentionMapper mapper, PlatformTransactionManager manager) {
        return new PgRetentionCleanup(mapper, manager);
    }

    @Bean
    PgWriterLeases pgWriterLeases(SessionMapper sessions, WriterLeaseMapper leases, PlatformTransactionManager manager,
                                  PgNotifications notifications) {
        return new PgWriterLeases(sessions, leases, manager, notifications);
    }

    @Bean
    PgMockHrmsSeed pgMockHrmsSeed(MockHrmsOrganizationMapper organization, MockHrmsDataMapper data,
                                PlatformTransactionManager manager, PgApprovalStore approvals) {
        return new PgMockHrmsSeed(organization, data, manager, approvals);
    }

    @Bean
    PgPolicyDocuments pgPolicyDocuments(PolicyDocumentMapper documents, PlatformTransactionManager manager) {
        return new PgPolicyDocuments(documents, manager);
    }

    @Bean
    PgNotifications pgNotifications(NotificationMapper mapper) {
        return new PgNotifications(mapper);
    }

    @Bean
    PgApprovalStore pgApprovalStore(ApprovalMapper approvals, PlatformTransactionManager manager, PgNotifications notifications) {
        return new PgApprovalStore(approvals, manager, notifications);
    }

    @Bean
    PgExtensionCatalog pgExtensionCatalog(ExtensionCatalogMapper catalog, PlatformTransactionManager manager,
                                          PgApprovalStore approvals) {
        return new PgExtensionCatalog(catalog, manager, approvals);
    }

    @Bean
    @ConditionalOnProperty(prefix = "astra.hrms", name = "mode", havingValue = "mock")
    ApplicationRunner mockHrmsSeedRunner(PgMockHrmsSeed seed) {
        return new MockSeedRunner(seed);
    }

    @Bean
    ApplicationListener<ApplicationReadyEvent> approvalStartupCheck(PgApprovalStore approvals) {
        // Boot 在全部 Runner 完成后发布此事件，校验通过才会宣告接受流量。
        return new ApplicationListener<ApplicationReadyEvent>() {
            @Override
            public void onApplicationEvent(ApplicationReadyEvent event) {
                approvals.verifyConfiguration();
            }
        };
    }

    private record MockSeedRunner(PgMockHrmsSeed seed) implements ApplicationRunner, Ordered {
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
            throw new IllegalStateException("无法加载 PostgreSQL Mapper XML", cause);
        }
    }
}
