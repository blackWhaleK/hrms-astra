package com.company.hrms.astra.hr.config;

import com.company.hrms.astra.spi.SpiChecks;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.net.URI;
import java.time.Duration;
import java.util.Set;

/** HTTP HRMS 的固定来源、路由、鉴权和独立熔断器参数，启动时绑定。 */
@ConfigurationProperties("astra.hrms")
public record HttpHrmsProperties(URI baseUrl, Set<String> allowedHosts, @DefaultValue("10000") int timeoutMs,
                                 @DefaultValue Paths paths, @DefaultValue Auth auth,
                                 @DefaultValue Breaker circuitBreaker) {
    public HttpHrmsProperties {
        allowedHosts = SpiChecks.names(allowedHosts, "hrms.allowedHosts");
        SpiChecks.require(timeoutMs > 0, "hrms.timeoutMs");
    }

    /** 相对于可信 HRMS 基址的路径。 */
    public record Paths(@DefaultValue("/identity") String identity, @DefaultValue("/subordinates") String subordinates,
                        @DefaultValue("/hrbp-scope") String hrbpScope, @DefaultValue("/receipts") String receipts,
                        @DefaultValue("/read") String read, @DefaultValue("/write") String write) {
    }

    /** 可选服务凭证，打印配置时始终省略凭证内容。 */
    public record Auth(@DefaultValue("Authorization") String header, @DefaultValue("") String token) {
        public Auth {
            SpiChecks.require("Authorization".equalsIgnoreCase(header)
                    || header.matches("[Xx]-[A-Za-z0-9-]+") && !"X-Rlzy-Id".equalsIgnoreCase(header), "hrms.auth.header");
            SpiChecks.require(token == null || token.chars().noneMatch(Character::isISOControl), "hrms.auth.token");
        }

        @Override
        public String toString() {
            return "Auth[header=" + header + "]";
        }
    }

    /** 三个熔断器使用相同阈值，分别跟踪各自通道的调用。 */
    public record Breaker(@DefaultValue("10") int slidingWindowSize, @DefaultValue("5") int minimumNumberOfCalls,
                          @DefaultValue("50") float failureRateThreshold, @DefaultValue("30s") Duration openWait,
                          @DefaultValue("2") int permittedCallsInHalfOpenState) {
        public Breaker {
            SpiChecks.require(minimumNumberOfCalls > 0 && minimumNumberOfCalls <= slidingWindowSize,
                    "hrms.circuitBreaker.minimumNumberOfCalls");
        }
    }
}
