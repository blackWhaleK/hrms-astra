package com.company.hrms.astra.store.pg;

import com.company.hrms.astra.store.pg.mapper.ContentBlobMapper;
import com.company.hrms.astra.store.pg.mapper.ExtensionCatalogMapper;
import com.company.hrms.astra.store.pg.mapper.MockHrmsDataMapper;
import com.company.hrms.astra.store.pg.mapper.MockHrmsOrganizationMapper;
import com.company.hrms.astra.store.pg.mapper.PolicyDocumentMapper;
import com.company.hrms.astra.store.pg.mapper.SessionMapper;
import com.company.hrms.astra.store.pg.mapper.WriterLeaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.mybatis.spring.SqlSessionTemplate;
import org.mybatis.spring.annotation.MapperScan;
import org.mybatis.spring.boot.autoconfigure.MybatisAutoConfiguration;
import org.mybatis.spring.boot.autoconfigure.MybatisProperties;
import org.mybatis.spring.boot.autoconfigure.SqlSessionFactoryBeanCustomizer;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnSingleCandidate;
import org.springframework.boot.autoconfigure.jdbc.DataSourceTransactionManagerAutoConfiguration;
import org.springframework.context.annotation.Bean;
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
    PgWriterLeases pgWriterLeases(SessionMapper sessions, WriterLeaseMapper leases, PlatformTransactionManager manager) {
        return new PgWriterLeases(sessions, leases, manager);
    }

    @Bean
    PgMockHrmsSeed pgMockHrmsSeed(MockHrmsOrganizationMapper organization, MockHrmsDataMapper data,
                                PlatformTransactionManager manager) {
        return new PgMockHrmsSeed(organization, data, manager);
    }

    @Bean
    PgPolicyDocuments pgPolicyDocuments(PolicyDocumentMapper documents, PlatformTransactionManager manager) {
        return new PgPolicyDocuments(documents, manager);
    }

    @Bean
    PgExtensionCatalog pgExtensionCatalog(ExtensionCatalogMapper catalog, PlatformTransactionManager manager) {
        return new PgExtensionCatalog(catalog, manager);
    }

    @Bean
    @ConditionalOnProperty(prefix = "astra.hrms", name = "mode", havingValue = "mock")
    ApplicationRunner mockHrmsSeedRunner(PgMockHrmsSeed seed) {
        return arguments -> seed.initialize();
    }

    private static Resource[] resolveMappers(ResourcePatternResolver resources) {
        try {
            return resources.getResources(MAPPER_LOCATIONS);
        } catch (IOException cause) {
            throw new IllegalStateException("无法加载 PostgreSQL Mapper XML", cause);
        }
    }
}
