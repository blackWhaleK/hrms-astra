package com.company.hrms.astra.hr.config;

import com.company.hrms.astra.hr.gateway.MockHrmsGateway;
import com.company.hrms.astra.spi.hrms.HrmsGateway;
import com.company.hrms.astra.store.pg.PgMockHrmsSeed;
import com.company.hrms.astra.store.pg.PgStoreAutoConfiguration;
import com.company.hrms.astra.store.pg.mapper.MockHrmsDataMapper;
import com.company.hrms.astra.store.pg.mapper.MockHrmsOrganizationMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;

import java.time.Clock;
import java.util.Arrays;
import java.util.stream.Collectors;

/** 注册 mock 模式的持久化网关，真实网关可通过同一 SPI 注入。 */
@AutoConfiguration(after = PgStoreAutoConfiguration.class)
@ConditionalOnBean(PgMockHrmsSeed.class)
@ConditionalOnProperty(prefix = "astra.hrms", name = "mode", havingValue = "mock")
public class HrGatewayAutoConfiguration {
    @Bean
    @ConditionalOnMissingBean(HrmsGateway.class)
    MockHrmsGateway mockHrmsGateway(MockHrmsOrganizationMapper organization, MockHrmsDataMapper data,
                                   @Value("${astra.identity.admin-rlzy-ids:}") String configuredAdmins) {
        var administrators = Arrays.stream(configuredAdmins.split(",")).map(String::strip)
                .filter(id -> !id.isEmpty()).collect(Collectors.toUnmodifiableSet());
        return new MockHrmsGateway(organization, data, Clock.systemDefaultZone(), administrators);
    }
}
