package com.company.hrms.astra.model.springai;

import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.spi.model.ModelMessage;
import com.company.hrms.astra.spi.model.ModelRequest;
import org.junit.jupiter.api.Test;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;

import java.util.List;
import java.util.Map;

import static com.company.hrms.astra.model.springai.SpringAiChatPromptTest.SAFETY;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RoutingModelAdapterTest {
    @Test
    void disabledDefaultDoesNotPreventQueueRecoveryAtStartup() {
        var env = new StandardEnvironment();
        env.getPropertySources().addFirst(new MapPropertySource("local", Map.of(
                "astra.llm.default-provider", "off", "astra.llm.providers.off.enabled", "false")));
        var adapter = new RoutingModelAdapter(env);
        assertThat(adapter.find(null)).isEmpty();
        assertThatThrownBy(() -> adapter.resolve(null)).isInstanceOf(AstraException.class);
    }

    @Test
    void routesOnlyEnabledProvidersWithoutReplacingTheLockedModel() throws Exception {
        var reply = OpenAiTestServer.Reply.json("""
                {"id":"reply","model":"locked","choices":[{"index":0,"finish_reason":"stop",
                 "message":{"role":"assistant","content":"完成"}}]}
                """);
        try (var server = new OpenAiTestServer("/chat", reply)) {
            var env = new StandardEnvironment();
            env.getPropertySources().addFirst(new MapPropertySource("local", Map.of(
                    "astra.llm.default-provider", "custom",
                    "astra.llm.providers.custom.protocol", "openai",
                    "astra.llm.providers.custom.model", "new-model",
                    "astra.llm.providers.custom.base-url", server.baseUrl(),
                    "astra.llm.providers.custom.completions-path", "/chat",
                    "astra.llm.providers.custom.api-key", "fixture",
                    "astra.llm.providers.custom.extra-body.thinking.type", "disabled",
                    "astra.llm.providers.off.enabled", "false")));
            var adapter = new RoutingModelAdapter(env);
            assertThat(adapter.providers()).hasSize(1);
            assertThat(adapter.resolve(null).model()).isEqualTo("new-model");
            assertThatThrownBy(() -> adapter.resolve("off")).isInstanceOf(AstraException.class);
            assertThatThrownBy(() -> adapter.resolve("absent")).isInstanceOf(AstraException.class);
            var request = new ModelRequest("locked", List.of(SAFETY), List.of(new ModelMessage.User("继续")),
                    List.of(), false, "RL01", "custom");
            assertThat(adapter.respond(request, delta -> {}).message().text()).isEqualTo("完成");
            assertThat(server.request().path("model").asText()).isEqualTo("locked");
            assertThat(server.request().at("/thinking/type").asText()).isEqualTo("disabled");
        }
    }
}
