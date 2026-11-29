package com.example.carpetai.config;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 配置存取（load/save/defaults/容错）纯逻辑测试。 */
class ModConfigTest {

    @TempDir
    Path tempDir;

    @BeforeEach
    void resetConfig() {
        ModConfig.resetForTest(tempDir.resolve("config.json"));
    }

    @Test
    void loadWithoutFileReturnsDefaultsAndCreatesFile() throws Exception {
        ModConfig cfg = ModConfig.load();
        assertEquals("openai", cfg.llmProvider);
        assertEquals("", cfg.apiUrl);
        assertEquals("", cfg.apiKey);
        assertEquals("gpt-4o-mini", cfg.model);
        assertEquals(2048, cfg.maxTokens);
        assertEquals(0.7, cfg.temperature, 1e-9);
        assertEquals(10, cfg.contextLength);
        assertEquals(0, cfg.maxTokenBudget);
        assertEquals(3, cfg.maxConcurrentTasks);
        assertEquals(2000, cfg.actionCooldownMs);
        assertEquals(100.0, cfg.maxMoveDistance, 1e-9);
        assertTrue(Files.exists(tempDir.resolve("config.json")),
                "缺失配置文件时应自动写出默认配置");
    }

    @Test
    void saveThenLoadRoundTripsAllFields() {
        ModConfig cfg = ModConfig.load();
        cfg.llmProvider = "anthropic";
        cfg.apiUrl = "https://example.com/v1";
        cfg.apiKey = "sk-test-123";
        cfg.model = "claude-sonnet-4-5";
        cfg.maxTokens = 1024;
        cfg.temperature = 0.3;
        cfg.contextLength = 5;
        cfg.maxTokenBudget = 5000;
        cfg.maxConcurrentTasks = 2;
        cfg.actionCooldownMs = 500;
        cfg.maxMoveDistance = 42.5;
        ModConfig.save();

        // 重置单例，强制下次 load 从磁盘重新读取
        ModConfig.resetForTest(tempDir.resolve("config.json"));
        ModConfig reloaded = ModConfig.load();
        assertEquals("anthropic", reloaded.llmProvider);
        assertEquals("https://example.com/v1", reloaded.apiUrl);
        assertEquals("sk-test-123", reloaded.apiKey);
        assertEquals("claude-sonnet-4-5", reloaded.model);
        assertEquals(1024, reloaded.maxTokens);
        assertEquals(0.3, reloaded.temperature, 1e-9);
        assertEquals(5, reloaded.contextLength);
        assertEquals(5000, reloaded.maxTokenBudget);
        assertEquals(2, reloaded.maxConcurrentTasks);
        assertEquals(500, reloaded.actionCooldownMs);
        assertEquals(42.5, reloaded.maxMoveDistance, 1e-9);
    }

    @Test
    void loadMergesPartialFileWithDefaults() throws Exception {
        Path file = tempDir.resolve("config.json");
        JsonObject obj = new JsonObject();
        obj.addProperty("model", "custom-model");
        obj.addProperty("maxTokens", 999);
        Files.writeString(file, obj.toString());

        ModConfig cfg = ModConfig.load();
        assertEquals("custom-model", cfg.model);
        assertEquals(999, cfg.maxTokens);
        // 未写的字段保持默认
        assertEquals("openai", cfg.llmProvider);
        assertEquals(2000, cfg.actionCooldownMs);
    }

    @Test
    void loadFallsBackToDefaultsOnMalformedJson() throws Exception {
        Files.writeString(tempDir.resolve("config.json"), "{ this is not valid json");
        ModConfig cfg = ModConfig.load();
        assertEquals("openai", cfg.llmProvider);
        assertEquals(2048, cfg.maxTokens);
        assertEquals("gpt-4o-mini", cfg.model);
    }

    @Test
    void loadFallsBackToDefaultsWhenJsonIsNotAnObject() throws Exception {
        Files.writeString(tempDir.resolve("config.json"), "[1, 2, 3]");
        ModConfig cfg = ModConfig.load();
        assertEquals("openai", cfg.llmProvider);
        assertEquals(2048, cfg.maxTokens);
    }

    @Test
    void saveWritesTmpFileThenReplacesTarget() throws Exception {
        ModConfig cfg = ModConfig.load();
        cfg.model = "round-trip-check";
        ModConfig.save();
        Path file = tempDir.resolve("config.json");
        Path tmp = tempDir.resolve("config.json.tmp");
        assertTrue(Files.exists(file));
        // 原子替换成功后临时文件不应残留
        assertTrue(Files.notExists(tmp), "tmp 文件应在替换后被清理");
        String json = Files.readString(file);
        assertTrue(json.contains("round-trip-check"));
    }

    @Test
    void saveWithoutLoadIsNoop() throws Exception {
        // INSTANCE 尚未创建时 save() 不应抛异常也不应写文件
        ModConfig.save();
        assertTrue(Files.notExists(tempDir.resolve("config.json")));
    }
}
