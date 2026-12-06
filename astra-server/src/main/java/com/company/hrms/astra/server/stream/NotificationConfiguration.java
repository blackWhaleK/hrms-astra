package com.company.hrms.astra.server.stream;

import com.company.hrms.astra.store.pg.notify.PgNotificationListener;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.jdbc.DataSourceProperties;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** 使用与业务数据源相同的 PG 参数建立独立长连接，避免占用 Hikari 事务连接池。 */
@Configuration(proxyBeanMethods = false)
public class NotificationConfiguration {
    private static final int CONNECTION_TIMEOUT_SECONDS = 3;

    @Bean
    PgNotificationListener pgNotificationListener(DataSourceProperties properties, ApplicationEventPublisher events,
                                                  @Value("${astra.pod-name:local-node}") String pod) {
        var source = new PGSimpleDataSource();
        source.setUrl(properties.determineUrl());
        source.setUser(properties.determineUsername());
        source.setPassword(properties.determinePassword());
        source.setApplicationName("astra-listen:" + pod);
        source.setLoginTimeout(CONNECTION_TIMEOUT_SECONDS);
        source.setConnectTimeout(CONNECTION_TIMEOUT_SECONDS);
        source.setSocketTimeout(CONNECTION_TIMEOUT_SECONDS);
        return new PgNotificationListener(source, events);
    }
}
