package com.company.hrms.astra.server;

import com.company.hrms.astra.ledger.Trace;
import com.company.hrms.astra.server.ServerIntegrationTest.Infrastructure;
import com.company.hrms.astra.server.ServerIntegrationTest.LiveStream;
import com.company.hrms.astra.server.identity.IdentityDirectory;
import com.company.hrms.astra.server.session.SessionViews;
import com.company.hrms.astra.spi.model.ModelProviderCatalog;
import com.company.hrms.astra.store.db.DbEventStore;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import static com.company.hrms.astra.protocol.EventTypes.*;
import static com.company.hrms.astra.server.ServerIntegrationTest.api;
import static org.assertj.core.api.Assertions.assertThat;

class ModelRoutingIntegrationTest {
    private static final String EMPLOYEE = "RL000009";
    private static final String ADMIN = "RL000001";
    private static final String SESSIONS = "/api/v1/sessions";
    private static final String APPROVALS = "/api/v1/approvals";

    @Test
    @Timeout(100)
    void restartsWithChangedDefaultsAndSwitchesOnlyAfterApprovalResume(@TempDir Path directory) throws Exception {
        try (var resources = new Infrastructure(); var xz = new MockXzGateway(directory);
             var openAi = new MockOpenAiGateway(ModelRoutingIntegrationTest::leave)) {
            String key;
            try (var first = launch(resources, xz, openAi, false)) {
                var profile = api(first).get("/api/v1/me", EMPLOYEE, 200);
                assertThat(profile.path("defaultModelProvider").asText()).isEqualTo("deepseek");
                assertThat(profile.path("modelProviders")).hasSize(2).allSatisfy(item -> assertThat(item.size()).isEqualTo(3));
                assertThat(profile.path("modelProviders")).extracting(item -> item.path("providerId").asText())
                        .containsExactly("deepseek", "intranet");
                assertThat(profile.at("/modelProviders/0/label").asText()).isEqualTo("DeepSeek");
                assertThat(profile.at("/modelProviders/1/label").asText()).isEqualTo("内网智能网关");
                assertThat(profile.at("/modelProviders/0/model").asText()).isEqualTo("openai-model");
                assertThat(profile.at("/modelProviders/1/model").asText()).isEqualTo("xz-model");
                assertThat(profile.toString()).doesNotContain("accessCode", "apiKey", "baseUrl", "headers",
                        "access-code", "api-key", "base-url", "fixture", xz.url(), openAi.url());
                key = parkAndEnqueue(first);
                assertThat(xz.requests).isEmpty();
                assertThat(openAi.chat).hasSize(1);
            }
            try (var second = launch(resources, xz, openAi, true)) {
                var client = api(second);
                var catalog = second.getBean(ModelProviderCatalog.class);
                assertThat(catalog.resolve(null).model()).isEqualTo("xz-model");
                assertThat(catalog.resolve("deepseek").model()).isEqualTo("changed-model");
                var decision = client.get(APPROVALS, ADMIN, 200).get(0);
                String path = APPROVALS + "/" + decision.path("decisionId").asText() + "/answer";
                try (var stream = new LiveStream(client.stream(SESSIONS + "/" + key, 0, null))) {
                    client.post(path, ADMIN, "{\"approve\":true,\"expectedRevision\":1}", 200);
                    var end = stream.await("ledger", data -> TURN_END.equals(data.path("type").asText())
                            && data.at("/data/turn").asInt() == 2);
                    assertThat(end.data().at("/data/reason").asText()).isEqualTo("completed");
                }
                assertThat(openAi.chat).hasSize(2).allSatisfy(body -> {
                    assertThat(body.path("model").asText()).isEqualTo("openai-model");
                    assertThat(body.path("stream").asBoolean()).isTrue();
                    assertThat(body.toString()).doesNotContain("第二问");
                });
                assertThat(openAi.chat.get(1).toString()).contains("receipt_id");
                assertThat(xz.requests).singleElement().satisfies(sent -> {
                    assertThat(sent.headers().getFirst("userId")).isEqualTo(EMPLOYEE);
                    assertThat(sent.headers().getFirst("enableThinking")).isEqualTo("false");
                    assertThat(sent.headers().getFirst("branchId")).isNull();
                    assertThat(sent.headers().getFirst("info")).isNull();
                    assertThat(sent.body().path("model").asText()).isEqualTo("xz-model");
                    assertThat(sent.body().path("stream").booleanValue()).isFalse();
                    assertThat(sent.body().path("messages").toString()).contains("第二问");
                });
                verifyAccounting(second, key);
            }
        }
    }

    @Test
    @Timeout(80)
    void missingCatalogReturnsEmptyOptionsAndNullDefault() throws Exception {
        try (var resources = new Infrastructure(); var openAi = new MockOpenAiGateway(ModelRoutingIntegrationTest::leave)) {
            var args = new ArrayList<>(List.of(resources.arguments(openAi.url())));
            args.removeIf(arg -> arg.startsWith("--astra.llm.default-provider="));
            args.add("--astra.llm.default-provider=false");
            try (var app = SpringApplication.run(AstraServerApplication.class, args.toArray(String[]::new))) {
                assertThat(app.getBeansOfType(ModelProviderCatalog.class)).isEmpty();
                var me = api(app).get("/api/v1/me", EMPLOYEE, 200);
                assertThat(me.path("modelProviders").isArray()).isTrue();
                assertThat(me.path("modelProviders")).isEmpty();
                assertThat(me.path("defaultModelProvider").isNull()).isTrue();
            }
        }
    }

    private static String parkAndEnqueue(ConfigurableApplicationContext app) throws Exception {
        var client = api(app);
        String key = client.post(SESSIONS, EMPLOYEE, "{\"agentId\":\"hr-self-service\"}", 201).path("sessionKey").asText();
        String path = SESSIONS + "/" + key;
        try (var stream = new LiveStream(client.stream(path, 0, null))) {
            client.post(path + "/messages", EMPLOYEE, """
                    {"clientId":"web","commandId":"apply","text":"申请年假"}
                    """, 202);
            stream.await("ledger", data -> TURN_END.equals(data.path("type").asText())
                    && "parked".equals(data.at("/data/reason").asText()));
        }
        assertThat(client.get(path, EMPLOYEE, 200).path("runState").asText()).isEqualTo("PARKED");
        var store = app.getBean(DbEventStore.class);
        var head = store.load(key).head();
        for (String provider : List.of("disabled", "unknown")) {
            var error = client.post(path + "/messages", EMPLOYEE, """
                    {"clientId":"web","commandId":"follow","text":"无效","modelProvider":"%s"}
                    """.formatted(provider), 400);
            assertThat(error.path("code").asText()).isEqualTo("E_RELATION");
            assertThat(error.path("message").asText()).contains("模型档位");
            assertThat(store.load(key).head()).isEqualTo(head);
        }
        var follow = client.post(path + "/messages", EMPLOYEE, """
                {"clientId":"web","commandId":"follow","text":"第二问","kind":"FOLLOW_UP","modelProvider":"intranet"}
                """, 202);
        assertThat(follow.path("accepted").asBoolean()).isTrue();
        assertThat(client.post(path + "/messages", EMPLOYEE, """
                {"clientId":"web","commandId":"follow","text":"重复","modelProvider":"deepseek"}
                """, 202).path("accepted").asBoolean()).isFalse();
        assertThat(store.load(key).events()).last().satisfies(row -> {
            assertThat(row.event().type()).isEqualTo(INBOX);
            assertThat(row.event().data().path("modelProvider").asText()).isEqualTo("intranet");
        });
        return key;
    }

    private static void verifyAccounting(ConfigurableApplicationContext app, String key) throws Exception {
        var owner = app.getBean(IdentityDirectory.class).find(EMPLOYEE).orElseThrow().actor();
        var trace = app.getBean(SessionViews.class).trace(key, owner);
        assertThat(trace.integrityStatus()).isEqualTo(Trace.IntegrityStatus.VERIFIED);
        var requests = trace.entries().stream().map(Trace.Entry::request).filter(Objects::nonNull).toList();
        assertThat(requests).extracting(Trace.RequestHeader::modelProvider).containsExactly("deepseek", "deepseek", "intranet");
        assertThat(requests).extracting(Trace.RequestHeader::model).containsExactly("openai-model", "openai-model", "xz-model");
        assertThat(requests).extracting(Trace.RequestHeader::streamingEnabled).containsExactly(true, true, false);
        assertThat(requests).extracting(request -> request.usage().inputTokens()).containsExactly(11L, 11L, 17L);
        var snapshot = app.getBean(DbEventStore.class).load(key);
        for (var type : List.of(TURN_START, REQUEST_HEADER, COST_LEDGER)) {
            var payloads = snapshot.events().stream().filter(row -> type.equals(row.event().type()))
                    .map(row -> row.event().data()).toList();
            assertThat(payloads).extracting(data -> data.path("modelProvider").asText())
                    .containsExactly("deepseek", "deepseek", "intranet");
            assertThat(payloads).extracting(data -> data.path("model").asText())
                    .containsExactly("openai-model", "openai-model", "xz-model");
        }
        var usage = api(app).get("/api/v1/admin/usage", ADMIN, 200);
        assertThat(usage).hasSize(2);
        assertThat(usage).extracting(row -> row.path("model").asText()).containsExactlyInAnyOrder("openai-model", "xz-model");
        for (var row : usage) {
            boolean openAi = "openai-model".equals(row.path("model").asText());
            assertThat(row.path("turnCount").asInt()).isOne();
            assertThat(row.path("inputTokens").asInt()).isEqualTo(openAi ? 22 : 17);
            assertThat(row.path("outputTokens").asInt()).isEqualTo(openAi ? 8 : 6);
        }
    }

    private static ConfigurableApplicationContext launch(Infrastructure resources, MockXzGateway xz,
                                                         MockOpenAiGateway openAi, boolean restarted) {
        var args = new ArrayList<>(List.of(resources.arguments(openAi.url())));
        args.removeIf(arg -> arg.startsWith("--astra.llm.default-provider=")
                || arg.startsWith("--astra.llm.providers.deepseek.model=")
                || arg.startsWith("--astra.llm.providers.intranet.enabled="));
        args.addAll(List.of("--astra.llm.default-provider=" + (restarted ? "intranet" : "deepseek"),
                "--astra.llm.providers.deepseek.model=" + (restarted ? "changed-model" : "openai-model"),
                "--astra.llm.providers.deepseek.streaming-enabled=" + !restarted,
                "--astra.llm.providers.disabled.enabled=false",
                "--astra.llm.providers.intranet.enabled=true", "--astra.llm.providers.intranet.base-url=" + xz.url(),
                "--astra.llm.providers.intranet.ssl-skip-verify=true", "--astra.llm.providers.intranet.access-code=fixture",
                "--astra.llm.providers.intranet.model=xz-model", "--astra.llm.providers.intranet.streaming-enabled=false"));
        return SpringApplication.run(AstraServerApplication.class, args.toArray(String[]::new));
    }

    private static List<JsonNode> leave(JsonNode body) {
        var messages = body.path("messages");
        boolean approved = "tool".equals(messages.get(messages.size() - 1).path("role").asText());
        var frames = approved ? MockOpenAiGateway.reply("已申请") : MockOpenAiGateway.propose("hr_leave_apply", """
                {"leave_type":"ANNUAL","start_date":"2026-12-15","end_date":"2026-12-16","reason":"私人安排"}
                """);
        var usage = JsonNodeFactory.instance.objectNode().put("id", "fixture-chat").put("model", "openai-model");
        usage.putArray("choices");
        usage.putObject("usage").put("prompt_tokens", 11).put("completion_tokens", 4).put("total_tokens", 15);
        var result = new ArrayList<>(frames);
        result.add(usage);
        return result;
    }
}
