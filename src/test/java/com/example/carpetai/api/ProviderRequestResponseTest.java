package com.example.carpetai.api;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 三家 provider 的请求体组装与响应解析（纯 Gson 逻辑，无网络）。 */
class ProviderRequestResponseTest {

    private static final List<Map<String, String>> HISTORY = List.of(
        Map.of("role", "user", "content", "hi"),
        Map.of("role", "assistant", "content", "hello")
    );

    // ---------- OpenAI ----------

    private final OpenAIProvider openai = new OpenAIProvider("https://api.openai.com/v1/chat/completions");

    @Test
    void openaiRequestBodyContainsSystemHistoryUserInOrder() {
        JsonObject body = openai.buildRequestBody("gpt-4o-mini", "sys", "do it", HISTORY, 2048, 0.7);
        assertEquals("gpt-4o-mini", body.get("model").getAsString());
        assertEquals(2048, body.get("max_tokens").getAsInt());
        assertEquals(0.7, body.get("temperature").getAsDouble(), 1e-9);

        JsonArray msgs = body.getAsJsonArray("messages");
        assertEquals(4, msgs.size(), "system + 2 history + user");
        assertEquals("system", msgs.get(0).getAsJsonObject().get("role").getAsString());
        assertEquals("sys", msgs.get(0).getAsJsonObject().get("content").getAsString());
        assertEquals("user", msgs.get(1).getAsJsonObject().get("role").getAsString());
        assertEquals("hi", msgs.get(1).getAsJsonObject().get("content").getAsString());
        assertEquals("assistant", msgs.get(2).getAsJsonObject().get("role").getAsString());
        assertEquals("user", msgs.get(3).getAsJsonObject().get("role").getAsString());
        assertEquals("do it", msgs.get(3).getAsJsonObject().get("content").getAsString());
    }

    @Test
    void openaiRequestBodyWithoutHistoryHasTwoMessages() {
        JsonObject body = openai.buildRequestBody("m", "sys", "do it", null, 100, 0.5);
        assertEquals(2, body.getAsJsonArray("messages").size());
    }

    @Test
    void openaiExtractContentReturnsMessageContent() {
        JsonObject resp = JsonParser.parseString(
            "{\"choices\":[{\"message\":{\"role\":\"assistant\",\"content\":\"{\\\"action\\\":\\\"WAIT\\\"}\"}}]}")
            .getAsJsonObject();
        assertEquals("{\"action\":\"WAIT\"}", openai.extractContent(resp));
    }

    @Test
    void openaiExtractContentDefendsAgainstBadShapes() {
        // 无 choices 且带 error 字段 → 明确报错并带 error 内容
        JsonObject withError = JsonParser.parseString(
            "{\"error\":{\"message\":\"bad key\"}}").getAsJsonObject();
        IllegalStateException e1 = assertThrows(IllegalStateException.class, () -> openai.extractContent(withError));
        assertTrue(e1.getMessage().contains("no choices"));
        assertTrue(e1.getMessage().contains("bad key"));

        // choices 为空数组
        JsonObject emptyChoices = JsonParser.parseString("{\"choices\":[]}").getAsJsonObject();
        assertThrows(IllegalStateException.class, () -> openai.extractContent(emptyChoices));

        // message 缺失但带 finish_reason → 报错带 finishReason
        JsonObject noMessage = JsonParser.parseString(
            "{\"choices\":[{\"finish_reason\":\"content_filter\"}]}").getAsJsonObject();
        IllegalStateException e2 = assertThrows(IllegalStateException.class, () -> openai.extractContent(noMessage));
        assertTrue(e2.getMessage().contains("finishReason=content_filter"), e2.getMessage());

        // content 为 null（reasoning/工具调用模型）
        JsonObject nullContent = JsonParser.parseString(
            "{\"choices\":[{\"finish_reason\":\"length\",\"message\":{\"role\":\"assistant\",\"content\":null}}]}")
            .getAsJsonObject();
        IllegalStateException e3 = assertThrows(IllegalStateException.class, () -> openai.extractContent(nullContent));
        assertTrue(e3.getMessage().contains("finishReason=length"), e3.getMessage());
    }

    @Test
    void openaiHeadersUseBearerAuth() {
        Map<String, String> headers = openai.headers("sk-abc");
        assertEquals("Bearer sk-abc", headers.get("Authorization"));
        assertEquals("application/json", headers.get("Content-Type"));
    }

    @Test
    void defaultProvidersAreAllRegistered() {
        // P1-5 回归：custom 等宣传的 provider 必须真实存在
        for (String name : new String[]{"openai", "anthropic", "google", "ollama", "groq", "custom"}) {
            LLMProvider p = LLMClient.getProvider(name);
            assertTrue(p != null, "provider '" + name + "' 应已注册");
            assertEquals(name, p.name());
        }
        assertNull(LLMClient.getProvider("definitely-not-a-provider"));
    }

    // ---------- Anthropic ----------

    private final AnthropicProvider anthropic = new AnthropicProvider("https://api.anthropic.com/v1/messages");

    @Test
    void anthropicRequestBodyUsesSystemFieldAndBlockContent() {
        JsonObject body = anthropic.buildRequestBody("claude-sonnet-4-5", "sys", "do it", HISTORY, 1024, 0.3);
        assertEquals("claude-sonnet-4-5", body.get("model").getAsString());
        assertEquals(1024, body.get("max_tokens").getAsInt());
        assertEquals(0.3, body.get("temperature").getAsDouble(), 1e-9);
        assertEquals("sys", body.get("system").getAsString(), "Anthropic 用独立 system 字段");

        JsonArray msgs = body.getAsJsonArray("messages");
        assertEquals(3, msgs.size());
        JsonObject first = msgs.get(0).getAsJsonObject();
        assertEquals("user", first.get("role").getAsString());
        JsonArray content = first.getAsJsonArray("content");
        assertEquals(1, content.size());
        assertEquals("text", content.get(0).getAsJsonObject().get("type").getAsString());
        assertEquals("hi", content.get(0).getAsJsonObject().get("text").getAsString());
        JsonObject last = msgs.get(2).getAsJsonObject();
        assertEquals("user", last.get("role").getAsString());
        assertEquals("do it", last.getAsJsonArray("content").get(0).getAsJsonObject().get("text").getAsString());
    }

    @Test
    void anthropicRequestBodyOmitsSystemWhenEmpty() {
        JsonObject body = anthropic.buildRequestBody("m", "", "do it", null, 100, 0.5);
        assertFalse(body.has("system"), "空 systemPrompt 不应产出 system 字段");
    }

    @Test
    void anthropicExtractContentSkipsThinkingBlocks() {
        // content[0] 是 thinking 块（无 text 字段）→ 取第一个 text 块而非 NPE
        JsonObject resp = JsonParser.parseString(
            "{\"content\":[{\"type\":\"thinking\",\"thinking\":\"...\"},{\"type\":\"text\",\"text\":\"hi there\"}]}")
            .getAsJsonObject();
        assertEquals("hi there", anthropic.extractContent(resp));
    }

    @Test
    void anthropicExtractContentDefendsAgainstBadShapes() {
        JsonObject emptyContent = JsonParser.parseString(
            "{\"stop_reason\":\"max_tokens\",\"content\":[]}").getAsJsonObject();
        IllegalStateException e = assertThrows(IllegalStateException.class, () -> anthropic.extractContent(emptyContent));
        assertTrue(e.getMessage().contains("stopReason=max_tokens"), e.getMessage());

        JsonObject noText = JsonParser.parseString(
            "{\"stop_reason\":\"tool_use\",\"content\":[{\"type\":\"tool_use\",\"id\":\"t\"}]}").getAsJsonObject();
        IllegalStateException e2 = assertThrows(IllegalStateException.class, () -> anthropic.extractContent(noText));
        assertTrue(e2.getMessage().contains("no text block"), e2.getMessage());
    }

    @Test
    void anthropicHeadersUseXApiKeyAndVersion() {
        Map<String, String> headers = anthropic.headers("ak-123");
        assertEquals("ak-123", headers.get("x-api-key"));
        assertEquals("2023-06-01", headers.get("anthropic-version"));
        assertFalse(headers.containsKey("Authorization"), "Anthropic 不用 Bearer 认证");
    }

    // ---------- Google ----------

    private final GoogleProvider google = new GoogleProvider("https://generativelanguage.googleapis.com/v1beta/models");

    @Test
    void googleRequestBodyMapsAssistantToModelAndUsesSystemInstruction() {
        JsonObject body = google.buildRequestBody("gemini-2.5-flash", "sys", "do it", HISTORY, 2048, 0.7);
        JsonArray contents = body.getAsJsonArray("contents");
        assertEquals(3, contents.size());
        // assistant → model 角色映射
        assertEquals("user", contents.get(0).getAsJsonObject().get("role").getAsString());
        assertEquals("model", contents.get(1).getAsJsonObject().get("role").getAsString());
        assertEquals("user", contents.get(2).getAsJsonObject().get("role").getAsString());
        assertEquals("do it", contents.get(2).getAsJsonObject().getAsJsonArray("parts")
            .get(0).getAsJsonObject().get("text").getAsString());

        JsonObject sysInst = body.getAsJsonObject("systemInstruction");
        assertEquals("sys", sysInst.getAsJsonArray("parts").get(0).getAsJsonObject().get("text").getAsString());

        JsonObject gen = body.getAsJsonObject("generationConfig");
        assertEquals(2048, gen.get("maxOutputTokens").getAsInt());
        assertEquals(0.7, gen.get("temperature").getAsDouble(), 1e-9);
    }

    @Test
    void googleRequestBodyOmitsSystemInstructionWhenEmpty() {
        JsonObject body = google.buildRequestBody("m", "", "do it", null, 100, 0.5);
        assertFalse(body.has("systemInstruction"));
    }

    @Test
    void googleExtractContentReturnsFirstTextPart() {
        JsonObject resp = JsonParser.parseString(
            "{\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"hello gemini\"}]}}]}").getAsJsonObject();
        assertEquals("hello gemini", google.extractContent(resp));
    }

    @Test
    void googleExtractContentDefendsAgainstBadShapes() {
        // 无 candidates 且带 promptFeedback → 报错带阻断原因
        JsonObject blocked = JsonParser.parseString(
            "{\"promptFeedback\":{\"blockReason\":\"SAFETY\"}}").getAsJsonObject();
        IllegalStateException e = assertThrows(IllegalStateException.class, () -> google.extractContent(blocked));
        assertTrue(e.getMessage().contains("SAFETY"), e.getMessage());

        // 无 candidates 也无 feedback → 报错带 unknown
        JsonObject noCandidates = JsonParser.parseString("{}").getAsJsonObject();
        IllegalStateException e2 = assertThrows(IllegalStateException.class, () -> google.extractContent(noCandidates));
        assertTrue(e2.getMessage().contains("unknown"), e2.getMessage());

        // candidate 无 content → 报错带 finishReason
        JsonObject noContent = JsonParser.parseString(
            "{\"candidates\":[{\"finishReason\":\"RECITATION\"}]}").getAsJsonObject();
        IllegalStateException e3 = assertThrows(IllegalStateException.class, () -> google.extractContent(noContent));
        assertTrue(e3.getMessage().contains("RECITATION"), e3.getMessage());

        // parts 为空数组 → 明确报错而非 IndexOOB（修复前 get(0) 越界）
        JsonObject emptyParts = JsonParser.parseString(
            "{\"candidates\":[{\"finishReason\":\"STOP\",\"content\":{\"parts\":[]}}]}").getAsJsonObject();
        IllegalStateException e4 = assertThrows(IllegalStateException.class, () -> google.extractContent(emptyParts));
        assertTrue(e4.getMessage().contains("no text part"), e4.getMessage());

        // parts 全是无 text 字段的块（函数调用）→ 明确报错而非 NPE（修复前 get("text") 为 null）
        JsonObject functionCallOnly = JsonParser.parseString(
            "{\"candidates\":[{\"finishReason\":\"STOP\",\"content\":{\"parts\":[{\"functionCall\":{\"name\":\"f\"}}]}}]}")
            .getAsJsonObject();
        IllegalStateException e5 = assertThrows(IllegalStateException.class, () -> google.extractContent(functionCallOnly));
        assertTrue(e5.getMessage().contains("no text part"), e5.getMessage());
    }

    @Test
    void googleHeadersUseApiKeyHeaderNotAuthorization() {
        Map<String, String> headers = google.headers("g-key-456");
        assertEquals("g-key-456", headers.get("x-goog-api-key"));
        assertFalse(headers.containsKey("Authorization"), "key 不应进 Authorization/URL");
    }
}
