package com.company.hrms.astra.recruit.config;

import com.company.hrms.astra.hr.config.HrGatewayAutoConfiguration;
import com.company.hrms.astra.hr.config.HrRuntimeAutoConfiguration;
import com.company.hrms.astra.hr.config.HttpHrmsGatewayAutoConfiguration;
import com.company.hrms.astra.recruit.gateway.HttpRecruitGateway;
import com.company.hrms.astra.recruit.gateway.MockRecruitGateway;
import com.company.hrms.astra.recruit.gateway.RecruitGateway;
import com.company.hrms.astra.recruit.plugin.RecruitResumePlugin;
import com.company.hrms.astra.spi.hrms.HrmsGateway;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;

import java.time.Clock;

/** 在扩展目录装配前注册线程安全的招聘网关和插件，招聘模式与 HRMS 模式独立。 */
@AutoConfiguration(after = {HrGatewayAutoConfiguration.class, HttpHrmsGatewayAutoConfiguration.class},
        before = HrRuntimeAutoConfiguration.class)
@EnableConfigurationProperties(RecruitProperties.class)
public class RecruitAutoConfiguration {
    @Bean
    @ConditionalOnMissingBean(RecruitGateway.class)
    RecruitGateway recruitGateway(RecruitProperties properties, ObjectProvider<Clock> clocks) {
        return switch (properties.mode()) {
            case MOCK -> new MockRecruitGateway(businessClock(clocks));
            case HTTP -> new HttpRecruitGateway(properties);
        };
    }

    @Bean
    @ConditionalOnBean(HrmsGateway.class)
    RecruitResumePlugin recruitResumePlugin(RecruitGateway recruit, HrmsGateway hrms, ObjectProvider<Clock> clocks) {
        return new RecruitResumePlugin(recruit, hrms, businessClock(clocks));
    }

    private static Clock businessClock(ObjectProvider<Clock> clocks) {
        return clocks.getIfAvailable(() -> Clock.system(RecruitGateway.BUSINESS_ZONE));
    }
}
