package com.company.hrms.astra.recruit.config;

import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.protocol.ErrorCode;
import com.company.hrms.astra.spi.SpiChecks;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.net.URI;
import java.util.Set;

/** 招聘网关的不可变配置，仅 HTTP 模式要求可信来源。诊断信息不包含服务凭证。 */
@ConfigurationProperties("astra.recruit")
public record RecruitProperties(@DefaultValue("mock") Mode mode, URI baseUrl, Set<String> allowedHosts,
                                @DefaultValue("10000") int timeoutMs, @DefaultValue("") String serviceToken) {
    public RecruitProperties {
        allowedHosts = allowedHosts == null ? Set.of() : Set.copyOf(allowedHosts);
        SpiChecks.require(timeoutMs > 0, "recruit.timeoutMs");
        SpiChecks.require(serviceToken != null && serviceToken.chars().noneMatch(Character::isISOControl),
                "recruit.serviceToken");
    }

    /** 只允许显式选择模拟或 HTTP，非法值在配置绑定时拒绝。 */
    public enum Mode { MOCK, HTTP }

    public URI recentEndpoint() {
        // 仅接受配置中的精确主机和普通路径前缀，禁止凭证、编码路径和查询串改变目标。
        if (baseUrl == null || baseUrl.getHost() == null || baseUrl.getUserInfo() != null
                || baseUrl.getQuery() != null || baseUrl.getFragment() != null
                || !("http".equalsIgnoreCase(baseUrl.getScheme()) || "https".equalsIgnoreCase(baseUrl.getScheme()))
                || baseUrl.getPort() == 0 || baseUrl.getPort() > 65535 || !baseUrl.normalize().equals(baseUrl)
                || !baseUrl.getRawPath().matches("[/A-Za-z0-9_.~-]*")
                || allowedHosts.stream().noneMatch(baseUrl.getHost()::equalsIgnoreCase)) {
            throw new AstraException(ErrorCode.E_FORBIDDEN, "招聘接口地址无效或不在白名单内");
        }
        return URI.create(baseUrl.toASCIIString().replaceFirst("/$", "") + "/resumes/recent");
    }

    @Override
    public String toString() {
        return "RecruitProperties[mode=" + mode + ", timeoutMs=" + timeoutMs + "]";
    }
}
