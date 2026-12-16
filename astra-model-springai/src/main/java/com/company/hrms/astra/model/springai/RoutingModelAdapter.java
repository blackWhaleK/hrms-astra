package com.company.hrms.astra.model.springai;

import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.protocol.ErrorCode;
import com.company.hrms.astra.spi.SpiChecks;
import com.company.hrms.astra.spi.model.ModelAdapter;
import com.company.hrms.astra.spi.model.ModelProviderCatalog;
import com.company.hrms.astra.spi.model.ModelRequest;
import com.company.hrms.astra.spi.model.ModelResponse;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.openai.api.OpenAiApi;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.core.env.Environment;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/** 只在启动时构建一次的档位注册表。选档与实际发送分开，续跑时不覆盖已冻结的请求参数。 */
public final class RoutingModelAdapter implements ModelAdapter, ModelProviderCatalog {
    private static final String ROOT = "astra.llm.providers";
    private static final int MAX_MODEL_LENGTH = 128;
    private final String defaultProvider;
    private final List<Provider> providers;
    private final Map<String, ModelAdapter> routes;

    RoutingModelAdapter(Environment environment) {
        var binder = Binder.get(environment);
        var config = binder.bind("astra.llm", Registry.class).get();
        defaultProvider = config.defaultProvider();
        SpiChecks.text(defaultProvider, "default-provider");
        SpiChecks.require(config.providers() != null, "astra.llm.providers");
        var enabled = new ArrayList<Provider>();
        var adapters = new LinkedHashMap<String, ModelAdapter>();
        config.providers().forEach((id, settings) -> {
            if (settings.enabled()) {
                enabled.add(settings.provider(id));
                adapters.put(id, settings.adapter(binder, ROOT + "." + id));
            }
        });
        routes = Map.copyOf(adapters);
        // 默认档位也可能在重启时被停用。由认领边界拒绝无法执行的命令，保留其他启用档位的服务能力。
        providers = List.copyOf(enabled);
    }

    @Override public String defaultProvider() { return defaultProvider; }
    @Override public List<Provider> providers() { return providers; }

    @Override
    public ModelResponse respond(ModelRequest request, Consumer<String> onTextDelta) {
        var selected = resolve(request.modelProvider());
        return routes.get(selected.providerId()).respond(request, onTextDelta);
    }

    record Registry(String defaultProvider, Map<String, Settings> providers) {
    }

    record Settings(@DefaultValue("true") boolean enabled, String label, String protocol,
                    String model, @DefaultValue("true") boolean streamingEnabled) {
        Provider provider(String id) {
            SpiChecks.text(protocol, "protocol");
            SpiChecks.require(SpiChecks.hasText(model) && model.length() <= MAX_MODEL_LENGTH, "model");
            return new Provider(id, SpiChecks.hasText(label) ? label : id, model, streamingEnabled);
        }

        ModelAdapter adapter(Binder binder, String prefix) {
            return switch (protocol) {
                case "xz-gateway" -> new XzGatewayModelAdapter(binder.bind(prefix, XzGatewayOptions.class).get());
                case "openai" -> openAi(binder, prefix);
                default -> throw new AstraException(ErrorCode.E_SEAM_MISSING, "模型档位协议不受支持");
            };
        }

        private ModelAdapter openAi(Binder binder, String prefix) {
            // 每个档位独享端点和凭据。避免 OpenAI、向量网关和公司内客户端互相继承认证配置。
            var api = OpenAiApi.builder().baseUrl(binder.bind(prefix + ".base-url", String.class).get())
                    .apiKey(binder.bind(prefix + ".api-key", String.class).get())
                    .completionsPath(binder.bind(prefix + ".completions-path", String.class).orElse("/v1/chat/completions"))
                    .build();
            var options = OpenAiChatOptions.builder().model(model)
                    .temperature(binder.bind(prefix + ".temperature", Double.class).orElse(0.2))
                    .extraBody(binder.bind(prefix + ".extra-body", Bindable.mapOf(String.class, Object.class)).orElse(Map.of()))
                    .internalToolExecutionEnabled(false).streamUsage(true).build();
            return new SpringAiModelAdapter(OpenAiChatModel.builder().openAiApi(api).defaultOptions(options).build());
        }
    }
}
