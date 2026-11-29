package com.example.carpetai.api;

import com.example.carpetai.config.ModConfig;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * LLMClient.complete() 端到端测试：用 MockWebServer 在 HTTP 层 mock 网络，
 * 覆盖请求组装、URL 覆盖、认证头、错误传播与响应解析。
 */
class LLMClientTest {

    @TempDir
    static Path tempDir;

    static MockWebServer server;

    @BeforeAll
    static void setUp() throws IOException {
        ModConfig.resetForTest(tempDir.resolve("config.json"));
        ModConfig.load();
        server = new MockWebServer();
        server.start();
    }

    @AfterAll
    static void tearDown() throws IOException {
        server.shutdown();
    }

    @BeforeEach
    void resetDefaults() {
        ModConfig cfg = ModConfig.load();
        cfg.llmProvider = "openai";
        cfg.apiUrl = "";
        cfg.apiKey = "sk-test";
        cfg.model = "gpt-4o-mini";
        cfg.maxTokens = 256;
        cfg.temperature = 0.5;
    }

    private RecordedRequest takeRequest() throws InterruptedException {
        RecordedRequest req = server.takeRequest(5, TimeUnit.SECONDS);
        assertTrue(req != null, "应在超时前收到 mock 服务器的请求");
        return req;
    }

    @Test
    void openaiSuccessSendsModelMessagesAndExtractsContent() throws Exception {
        ModConfig cfg = ModConfig.load();
        cfg.apiUrl = server.url("/v1/chat/completions").toString();

        server.enqueue(new MockResponse().setBody(
            "{\"choices\":[{\"message\":{\"role\":\"assistant\",\"content\":\"{\\\"action\\\":\\\"WAIT\\\"}\"}}]}"));

        String result = LLMClient.complete("You are a bot", "walk to 1,2,3");

        assertEquals("{\"action\":\"WAIT\"}", result);
        RecordedRequest req = takeRequest();
        assertEquals("/v1/chat/completions", req.getPath());
        assertEquals("POST", req.getMethod());
        assertEquals("Bearer sk-test", req.getHeader("Authorization"));

        JsonObject body = JsonParser.parseString(req.getBody().readUtf8()).getAsJsonObject();
        assertEquals("gpt-4o-mini", body.get("model").getAsString());
        assertEquals(256, body.get("max_tokens").getAsInt());
        assertEquals(0.5, body.get("temperature").getAsDouble(), 1e-9);
        JsonArray msgs = body.getAsJsonArray("messages");
        assertEquals(2, msgs.size(), "无历史 → system + user");
        assertEquals("system", msgs.get(0).getAsJsonObject().get("role").getAsString());
        assertEquals("You are a bot", msgs.get(0).getAsJsonObject().get("content").getAsString());
        assertEquals("walk to 1,2,3", msgs.get(1).getAsJsonObject().get("content").getAsString());
    }

    @Test
    void googleSuccessUsesModelPathAndKeyHeaderOnly() throws Exception {
        ModConfig cfg = ModConfig.load();
        cfg.llmProvider = "google";
        cfg.model = "gemini-2.5-flash";
        cfg.apiKey = "g-secret-key";
        // 故意带尾斜杠，验证 google 分支会先剥掉再拼模型路径
        cfg.apiUrl = server.url("/v1beta/models/").toString();

        server.enqueue(new MockResponse().setBody(
            "{\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"gemini says hi\"}]}}]}"));

        String result = LLMClient.complete("sys", "do it");

        assertEquals("gemini says hi", result);
        RecordedRequest req = takeRequest();
        assertEquals("/v1beta/models/gemini-2.5-flash:generateContent", req.getPath());
        assertEquals("g-secret-key", req.getHeader("x-goog-api-key"));
        assertKeyNotInUrl(req);
    }

    private void assertKeyNotInUrl(RecordedRequest req) {
        assertTrue(!req.getPath().contains("g-secret-key"),
            "Google key 必须走请求头，不允许出现在 URL（P1-4 回归）");
        assertTrue(req.getHeader("Authorization") == null);
    }

    @Test
    void customProviderReusesOpenAIProtocolWithConfiguredUrl() throws Exception {
        ModConfig cfg = ModConfig.load();
        cfg.llmProvider = "custom";
        cfg.apiUrl = server.url("/proxy/chat/completions").toString();

        server.enqueue(new MockResponse().setBody(
            "{\"choices\":[{\"message\":{\"content\":\"custom ok\"}}]}"));

        assertEquals("custom ok", LLMClient.complete("sys", "do it"));
        RecordedRequest req = takeRequest();
        assertEquals("/proxy/chat/completions", req.getPath());
        assertEquals("Bearer sk-test", req.getHeader("Authorization"), "custom 复用 OpenAI 认证语义");
    }

    @Test
    void customProviderWithoutApiUrlGivesActionableError() {
        ModConfig cfg = ModConfig.load();
        cfg.llmProvider = "custom";
        cfg.apiUrl = "";

        IOException e = assertThrows(IOException.class, () -> LLMClient.complete("sys", "do it"));
        assertTrue(e.getMessage().contains("LLM API URL is empty"), e.getMessage());
        assertTrue(e.getMessage().contains("apiUrl"), "报错应告诉用户去配置 apiUrl");
    }

    @Test
    void unknownProviderGivesClearError() {
        ModConfig cfg = ModConfig.load();
        cfg.llmProvider = "no-such-provider";

        IOException e = assertThrows(IOException.class, () -> LLMClient.complete("sys", "do it"));
        assertTrue(e.getMessage().contains("Unknown LLM provider: no-such-provider"), e.getMessage());
    }

    @Test
    void httpErrorSurfacesStatusCode() throws Exception {
        ModConfig cfg = ModConfig.load();
        cfg.apiUrl = server.url("/v1/chat/completions").toString();
        server.enqueue(new MockResponse().setResponseCode(500).setBody("boom"));

        IOException e = assertThrows(IOException.class, () -> LLMClient.complete("sys", "do it"));
        assertTrue(e.getMessage().contains("LLM API returned 500"), e.getMessage());
        drainRequest(); // 消费掉本用例产生的请求，避免污染后续用例
    }

    @Test
    void nonJsonResponseBecomesIOExceptionWithTruncatedBody() throws Exception {
        ModConfig cfg = ModConfig.load();
        cfg.apiUrl = server.url("/v1/chat/completions").toString();
        String longHtml = "<html>" + "x".repeat(500) + "</html>";
        server.enqueue(new MockResponse().setBody(longHtml));

        // 修复前：裸 JsonSyntaxException 外泄；修复后统一 IOException 且错误体截断
        IOException e = assertThrows(IOException.class, () -> LLMClient.complete("sys", "do it"));
        assertTrue(e.getMessage().contains("invalid JSON"), e.getMessage());
        assertTrue(e.getMessage().length() < 300, "错误消息应截断，不应包含整个 HTML 错误页");
        drainRequest();
    }

    /** 消费 mock 服务器收到的请求（供不出错但也不断言请求内容的用例收尾）。 */
    private void drainRequest() {
        try {
            server.takeRequest(2, TimeUnit.SECONDS);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
    }

    @Test
    void historySnapshotIsSentInRequest() throws Exception {
        ModConfig cfg = ModConfig.load();
        cfg.apiUrl = server.url("/v1/chat/completions").toString();
        server.enqueue(new MockResponse().setBody(
            "{\"choices\":[{\"message\":{\"content\":\"ok\"}}]}"));

        var history = java.util.List.of(
            java.util.Map.of("role", "user", "content", "earlier question"),
            java.util.Map.of("role", "assistant", "content", "earlier answer"));
        LLMClient.complete("sys", "new prompt", history);

        RecordedRequest req = takeRequest();
        JsonObject body = JsonParser.parseString(req.getBody().readUtf8()).getAsJsonObject();
        JsonArray msgs = body.getAsJsonArray("messages");
        assertEquals(4, msgs.size(), "system + 2 history + user");
        assertEquals("earlier question", msgs.get(1).getAsJsonObject().get("content").getAsString());
        assertEquals("earlier answer", msgs.get(2).getAsJsonObject().get("content").getAsString());
        assertEquals("new prompt", msgs.get(3).getAsJsonObject().get("content").getAsString());
    }
}
