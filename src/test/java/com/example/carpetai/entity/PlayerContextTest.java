package com.example.carpetai.entity;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 假人上下文（对话历史裁剪/快照/token 配额/冷却）纯逻辑测试。 */
class PlayerContextTest {

    @Test
    void addDialogueRecordsRoleAndContent() {
        PlayerContext ctx = new PlayerContext("Bob");
        ctx.addDialogue("user", "hello");
        ctx.addDialogue("assistant", "hi there");
        List<Map<String, String>> snap = ctx.snapshotHistory();
        assertEquals(2, snap.size());
        assertEquals("user", snap.get(0).get("role"));
        assertEquals("hello", snap.get(0).get("content"));
        assertEquals("assistant", snap.get(1).get("role"));
    }

    @Test
    void trimHistoryKeepsLastNRounds() {
        PlayerContext ctx = new PlayerContext("Bob");
        for (int i = 0; i < 5; i++) {
            ctx.addDialogue("user", "u" + i);
            ctx.addDialogue("assistant", "a" + i);
        }
        ctx.trimHistory(2);
        List<Map<String, String>> snap = ctx.snapshotHistory();
        assertEquals(4, snap.size(), "2 轮 = 4 条消息");
        // 保留的是最近 2 轮（第 4、5 轮），裁掉最早的 3 轮
        assertEquals("u3", snap.get(0).get("content"));
        assertEquals("a3", snap.get(1).get("content"));
        assertEquals("u4", snap.get(2).get("content"));
        assertEquals("a4", snap.get(3).get("content"));
    }

    @Test
    void trimHistoryWithZeroRoundsClearsAll() {
        PlayerContext ctx = new PlayerContext("Bob");
        ctx.addDialogue("user", "hello");
        ctx.trimHistory(0);
        assertEquals(0, ctx.snapshotHistory().size());
    }

    @Test
    void snapshotIsDefensiveCopyIndependentOfOriginal() {
        PlayerContext ctx = new PlayerContext("Bob");
        ctx.addDialogue("user", "hi");
        List<Map<String, String>> snap = ctx.snapshotHistory();
        assertNotSame(ctx.dialogueHistory, snap);
        // 修改快照不影响原历史
        snap.clear();
        assertEquals(1, ctx.snapshotHistory().size());
        // 后续写入不回写快照
        List<Map<String, String>> snap2 = ctx.snapshotHistory();
        ctx.addDialogue("assistant", "yo");
        assertEquals(1, snap2.size());
    }

    @Test
    void clearDialogueEmptiesHistory() {
        PlayerContext ctx = new PlayerContext("Bob");
        ctx.addDialogue("user", "hi");
        ctx.clearDialogue();
        assertEquals(0, ctx.snapshotHistory().size());
    }

    @Test
    void isOverBudgetSemantics() {
        PlayerContext ctx = new PlayerContext("Bob");
        // budget=0 表示不限制
        ctx.tokenBudget = 0;
        ctx.tokenUsage = 999999;
        assertFalse(ctx.isOverBudget());

        ctx.tokenBudget = 100;
        ctx.tokenUsage = 99;
        assertFalse(ctx.isOverBudget());
        ctx.tokenUsage = 100;
        assertTrue(ctx.isOverBudget());
        ctx.tokenUsage = 150;
        assertTrue(ctx.isOverBudget());
    }

    @Test
    void canActRespectsCooldown() {
        PlayerContext ctx = new PlayerContext("Bob");
        // 从未行动过 → 可以立即行动
        assertTrue(ctx.canAct(2000));

        long now = System.currentTimeMillis();
        ctx.lastActionTime = now;
        assertFalse(ctx.canAct(2000), "冷却未过应拒绝行动");
        ctx.lastActionTime = now - 2001;
        assertTrue(ctx.canAct(2000), "冷却已过应允许行动");
    }

    @Test
    void busyFlagIsVolatileFieldDefaultsFalse() {
        PlayerContext ctx = new PlayerContext("Bob");
        assertFalse(ctx.isBusy);
        ctx.isBusy = true;
        assertTrue(ctx.isBusy);
    }
}
