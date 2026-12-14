package com.company.hrms.astra.server;

import com.company.hrms.astra.search.es7.Es7RetrievalMode;
import org.springframework.ai.model.openai.autoconfigure.OpenAiEmbeddingAutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigurationImportFilter;
import org.springframework.boot.autoconfigure.AutoConfigurationMetadata;
import org.springframework.context.EnvironmentAware;
import org.springframework.core.env.Environment;

/** 服务启动时按检索模式筛选向量自动配置，不影响聊天模型或用户提供的向量端口。 */
public final class PolicyEmbeddingImportFilter implements AutoConfigurationImportFilter, EnvironmentAware {
    private Es7RetrievalMode mode;

    @Override
    public void setEnvironment(Environment environment) {
        mode = Es7RetrievalMode.parse(environment.getProperty(Es7RetrievalMode.PROPERTY));
    }

    @Override
    public boolean[] match(String[] candidates, AutoConfigurationMetadata metadata) {
        // Spring AI 默认创建向量模型。纯文本部署应在绑定向量网关参数之前排除它。
        var matches = new boolean[candidates.length];
        for (int i = 0; i < candidates.length; i++) {
            matches[i] = mode == Es7RetrievalMode.HYBRID
                    || !OpenAiEmbeddingAutoConfiguration.class.getName().equals(candidates[i]);
        }
        return matches;
    }
}
