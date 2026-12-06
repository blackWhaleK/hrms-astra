package com.company.hrms.astra.server.session;

import com.company.hrms.astra.protocol.Aes256Gcm;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** 装配会话服务使用的认证加密配置。 */
@Configuration(proxyBeanMethods = false)
public class SessionConfiguration {
    @Bean
    Aes256Gcm detailsCipher(@Value("${astra.security.details-aes-key-base64}") String key) {
        return Aes256Gcm.fromBase64(key);
    }
}
