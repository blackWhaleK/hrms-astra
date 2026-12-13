package com.company.hrms.astra.server.runtime;

import net.javacrumbs.shedlock.core.LockProvider;
import com.company.hrms.astra.store.db.mapper.RetentionMapper;
import net.javacrumbs.shedlock.spring.annotation.EnableSchedulerLock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.EnableScheduling;



@Configuration(proxyBeanMethods = false)
@EnableScheduling
@EnableSchedulerLock(defaultLockAtMostFor = "PT30M")
class RetentionScheduling {
    @Bean
    LockProvider retentionLockProvider(RetentionMapper mapper, @Value("${astra.pod-name}") String pod) {
        return new RetentionLockProvider(mapper, pod);
    }
}
