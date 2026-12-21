package com.company.hrms.astra.hr.config;

import com.company.hrms.astra.hr.http.HttpHrmsGateway;
import com.company.hrms.astra.spi.hrms.HrmsGateway;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.core5.util.Timeout;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.http.client.HttpComponentsClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

/** 仅在 HTTP 模式下装配可关闭的专用连接池和 HRMS 网关。 */
@AutoConfiguration(before = HrRuntimeAutoConfiguration.class)
@ConditionalOnProperty(prefix = "astra.hrms", name = "mode", havingValue = "http")
@ConditionalOnMissingBean(HrmsGateway.class)
@EnableConfigurationProperties(HttpHrmsProperties.class)
public class HttpHrmsGatewayAutoConfiguration {
    @Bean(destroyMethod = "close")
    CloseableHttpClient hrmsHttpTransport(HttpHrmsProperties settings) {
        var timeout = Timeout.ofMilliseconds(settings.timeoutMs());
        var connection = ConnectionConfig.custom().setConnectTimeout(timeout).setSocketTimeout(timeout).build();
        var pool = PoolingHttpClientConnectionManagerBuilder.create().setDefaultConnectionConfig(connection).build();
        var requests = RequestConfig.custom().setConnectionRequestTimeout(timeout).setResponseTimeout(timeout)
                .setAuthenticationEnabled(false).build();
        // 写请求脱离 Astra 意图和原键查单流程后没有第二次传输机会。
        return HttpClients.custom().setConnectionManager(pool).setDefaultRequestConfig(requests)
                .disableAutomaticRetries().disableRedirectHandling().disableCookieManagement().build();
    }

    @Bean
    HttpHrmsGateway httpHrmsGateway(CloseableHttpClient hrmsHttpTransport, HttpHrmsProperties settings) {
        var factory = new HttpComponentsClientHttpRequestFactory(hrmsHttpTransport);
        return new HttpHrmsGateway(RestClient.builder().requestFactory(factory).build(), settings);
    }
}
