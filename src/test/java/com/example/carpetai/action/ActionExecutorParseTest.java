package com.example.carpetai.action;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** LLM 响应文本 → 动作 JSON 的解析（extractJson 容错）纯逻辑测试。 */
class ActionExecutorParseTest {

    // ---------- parseActionType ----------

    @Test
    void parsesPlainJson() {
        assertEquals("MOVE", ActionExecutor.parseActionType("{\"action\":\"MOVE\",\"x\":1,\"y\":2,\"z\":3}"));
    }

    @Test
    void parsesLowercaseActionTypeAsUpper() {
        assertEquals("CHAT", ActionExecutor.parseActionType("{\"action\":\"chat\",\"message\":\"hi\"}"));
    }

    @Test
    void parsesJsonFencedWithLanguageTag() {
        String resp = "Here is my plan:\n```json\n{\"action\":\"JUMP\"}\n```\nDone!";
        assertEquals("JUMP", ActionExecutor.parseActionType(resp));
    }

    @Test
    void parsesJsonFencedWithoutLanguageTag() {
        String resp = "```\n{\"action\":\"DROP\"}\n```";
        assertEquals("DROP", ActionExecutor.parseActionType(resp));
    }

    @Test
    void parsesProseWrappedJson() {
        String resp = "Sure! I will jump. {\"action\":\"JUMP\"} Let me know if you need more.";
        assertEquals("JUMP", ActionExecutor.parseActionType(resp));
    }

    @Test
    void returnsNullForNoJson() {
        assertNull(ActionExecutor.parseActionType("I will walk there myself, thanks!"));
    }

    @Test
    void returnsNullForInvalidJson() {
        assertNull(ActionExecutor.parseActionType("{\"action\": }"));
    }

    @Test
    void returnsNullForJsonObjectWithoutActionField() {
        assertNull(ActionExecutor.parseActionType("{\"x\":1,\"y\":2,\"z\":3}"));
    }

    @Test
    void returnsNullForNonObjectJson() {
        assertNull(ActionExecutor.parseActionType("[1,2,3]"));
        assertNull(ActionExecutor.parseActionType("\"just a string\""));
    }

    // ---------- parseWaitSeconds ----------

    @Test
    void parsesWaitSeconds() {
        assertEquals(5, ActionExecutor.parseWaitSeconds("{\"action\":\"WAIT\",\"seconds\":5}"));
    }

    @Test
    void waitSecondsDefaultsToOneWhenMissing() {
        assertEquals(1, ActionExecutor.parseWaitSeconds("{\"action\":\"WAIT\"}"));
        assertEquals(1, ActionExecutor.parseWaitSeconds("no json at all"));
    }

    @Test
    void waitSecondsClampsNegativeToZero() {
        assertEquals(0, ActionExecutor.parseWaitSeconds("{\"action\":\"WAIT\",\"seconds\":-10}"));
    }

    @Test
    void waitSecondsPassesThroughLargeValues() {
        // 截断到 30s 的责任在调用方（ModCommands 对 worker sleep 做 min(30)），解析层原样返回
        assertEquals(60, ActionExecutor.parseWaitSeconds("{\"action\":\"WAIT\",\"seconds\":60}"));
    }

    @Test
    void parsesWaitSecondsFromFencedJson() {
        assertEquals(3, ActionExecutor.parseWaitSeconds("```json\n{\"action\":\"WAIT\",\"seconds\":3}\n```"));
    }
}
