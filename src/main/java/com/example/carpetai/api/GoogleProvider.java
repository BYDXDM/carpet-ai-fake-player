package com.example.carpetai.api;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.List;
import java.util.Map;

/**
 * Google Gemini 提供商。
 * 协议：/v1beta/models/{model}:generateContent，使用 x-goog-api-key 请求头认证
 * （key 不进 URL，避免泄漏进异常消息、代理与中间设备日志）。
 */
public class GoogleProvider implements LLMProvider {

    private final String url;

    public GoogleProvider(String url) {
        this.url = url;
    }

    @Override
    public String name() { return "google"; }

    @Override
    public String apiUrl() { return url; }

    @Override
    public JsonObject buildRequestBody(String model, String systemPrompt, String userPrompt,
                                        List<Map<String, String>> history, int maxTokens, double temperature) {
        JsonObject body = new JsonObject();

        // Gemini 用 systemInstruction 和 contents
        JsonArray contents = new JsonArray();

        if (history != null) {
            for (Map<String, String> h : history) {
                JsonObject msg = new JsonObject();
                msg.addProperty("role", h.get("role").equals("assistant") ? "model" : "user");
                JsonArray parts = new JsonArray();
                JsonObject part = new JsonObject();
                part.addProperty("text", h.get("content"));
                parts.add(part);
                msg.add("parts", parts);
                contents.add(msg);
            }
        }

        JsonObject userMsg = new JsonObject();
        userMsg.addProperty("role", "user");
        JsonArray parts = new JsonArray();
        JsonObject part = new JsonObject();
        part.addProperty("text", userPrompt);
        parts.add(part);
        userMsg.add("parts", parts);
        contents.add(userMsg);

        body.add("contents", contents);

        if (systemPrompt != null && !systemPrompt.isEmpty()) {
            JsonObject sysInst = new JsonObject();
            JsonArray sysParts = new JsonArray();
            JsonObject sysPart = new JsonObject();
            sysPart.addProperty("text", systemPrompt);
            sysParts.add(sysPart);
            sysInst.add("parts", sysParts);
            body.add("systemInstruction", sysInst);
        }

        JsonObject genConfig = new JsonObject();
        genConfig.addProperty("maxOutputTokens", maxTokens);
        genConfig.addProperty("temperature", temperature);
        body.add("generationConfig", genConfig);

        return body;
    }

    @Override
    public String extractContent(JsonObject responseBody) {
        var candidates = responseBody.getAsJsonArray("candidates");
        if (candidates == null || candidates.size() == 0) {
            String reason = responseBody.has("promptFeedback")
                ? responseBody.getAsJsonObject("promptFeedback").toString() : "unknown";
            throw new IllegalStateException("Gemini returned no candidates (prompt blocked: " + reason + ")");
        }
        var candidate = candidates.get(0).getAsJsonObject();
        if (!candidate.has("content") || !candidate.getAsJsonObject("content").has("parts")) {
            throw new IllegalStateException("Gemini returned no content (finishReason="
                + candidate.get("finishReason") + ")");
        }
        // 与 OpenAI/Anthropic 同款防御：parts 可能为空，或全部是无 text 字段的块
        // （函数调用/思考块）。修复前直接取 parts[0].text，会抛 IndexOOB/NPE。
        var parts = candidate.getAsJsonObject("content").getAsJsonArray("parts");
        for (var part : parts) {
            JsonObject obj = part.getAsJsonObject();
            if (obj.has("text") && !obj.get("text").isJsonNull()) {
                return obj.get("text").getAsString();
            }
        }
        throw new IllegalStateException("Gemini returned no text part (finishReason="
            + candidate.get("finishReason") + ")");
    }

    @Override
    public Map<String, String> headers(String apiKey) {
        // Gemini 官方 REST API 支持 x-goog-api-key 请求头认证，key 不再拼进 URL
        return Map.of(
            "Content-Type", "application/json",
            "x-goog-api-key", apiKey
        );
    }
}