package com.company.hrms.astra.spi.model;

import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.protocol.ErrorCode;

import java.util.List;
import java.util.Optional;

/** 只读档位目录。可跨会话共享，只向内核公开非敏感配置。 */
public interface ModelProviderCatalog {
    String defaultProvider();

    List<Provider> providers();

    default Optional<Provider> find(String requested) {
        String id = requested == null || requested.isBlank() ? defaultProvider() : requested;
        return providers().stream().filter(provider -> provider.providerId().equals(id)).findFirst();
    }

    default Provider resolve(String requested) {
        return find(requested).orElseThrow(() -> new AstraException(ErrorCode.E_SEAM_MISSING, "模型档位不存在或未启用"));
    }

    /** 开启新回合时可供选择的不可变档位。 */
    record Provider(String providerId, String label, String model, boolean streamingEnabled) {
    }
}
