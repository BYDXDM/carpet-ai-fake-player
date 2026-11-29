package com.example.carpetai.action;

import com.example.carpetai.config.ModConfig;
import com.example.carpetai.entity.PlayerContext;
import net.minecraft.block.BlockState;
import net.minecraft.entity.Entity;
import net.minecraft.item.ItemStack;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.PlayerManager;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.text.Text;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.doubleThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * ActionExecutor.execute 的动作分发与参数校验测试。
 * Minecraft 侧（ServerPlayerEntity/ServerWorld/PlayerManager 等）一律 Mockito mock，
 * 只覆盖纯逻辑分支（距离/冷却/参数边界/动作分发）。
 */
class ActionExecutorExecuteTest {

    @TempDir
    static Path tempDir;

    private final ServerPlayerEntity player = mock(ServerPlayerEntity.class);
    private final ServerWorld world = mock(ServerWorld.class);
    private final MinecraftServer server = mock(MinecraftServer.class);
    private final PlayerManager playerManager = mock(PlayerManager.class);

    @BeforeAll
    static void initConfig() {
        // headless JVM 手动补齐服务端启动流程：
        // 1) 从 jar 内 version.json 读取游戏版本（正常由启动器/loader 完成）
        net.minecraft.SharedConstants.createGameVersion();
        // 2) 引导注册表（实体类静态初始化会访问 game_event 等注册表）
        net.minecraft.Bootstrap.initialize();
        ModConfig.resetForTest(tempDir.resolve("config.json"));
        ModConfig.load(); // 默认 maxMoveDistance=100, actionCooldownMs=2000
    }

    /** 公共桩：实体名 + 世界广播链。 */
    private void stubPlayerBasics() {
        when(player.getName()).thenReturn(Text.literal("Bob"));
        when(player.getEntityWorld()).thenReturn(world);
        when(world.getServer()).thenReturn(server);
        when(server.getPlayerManager()).thenReturn(playerManager);
    }

    // ---------- 基础分支 ----------

    @Test
    void moveWithinLimitTeleports() {
        when(player.getX()).thenReturn(0.0);
        when(player.getY()).thenReturn(0.0);
        when(player.getZ()).thenReturn(0.0);

        assertTrue(ActionExecutor.execute(player, "{\"action\":\"MOVE\",\"x\":10,\"y\":64,\"z\":20}", null));
        verify(player).setPosition(10.0, 64.0, 20.0);
    }

    @Test
    void moveBeyondLimitIsRejectedAndAnnounced() {
        stubPlayerBasics();
        when(player.getX()).thenReturn(0.0);
        when(player.getY()).thenReturn(0.0);
        when(player.getZ()).thenReturn(0.0);

        assertFalse(ActionExecutor.execute(player, "{\"action\":\"MOVE\",\"x\":1000,\"y\":0,\"z\":0}", null),
                "超过 maxMoveDistance(100) 的移动应被拒绝");
        verify(player, never()).setPosition(anyDouble(), anyDouble(), anyDouble());
        verify(playerManager).broadcast(
                org.mockito.ArgumentMatchers.argThat(t -> t.getString().contains("I can't move that far")),
                eq(false));
    }

    @Test
    void moveExactlyAtLimitIsAllowed() {
        // 距离恰好等于上限（检查为 dist > limit 才拒绝）
        when(player.getX()).thenReturn(0.0);
        when(player.getY()).thenReturn(0.0);
        when(player.getZ()).thenReturn(0.0);

        assertTrue(ActionExecutor.execute(player, "{\"action\":\"MOVE\",\"x\":100,\"y\":0,\"z\":0}", null));
        verify(player).setPosition(100.0, 0.0, 0.0);
    }

    @Test
    void lookSetsYawAndPitch() {
        assertTrue(ActionExecutor.execute(player, "{\"action\":\"LOOK\",\"yaw\":90,\"pitch\":-30}", null));
        verify(player).setYaw(90.0F);
        verify(player).setPitch(-30.0F);
    }

    @Test
    void lookWithoutParamsKeepsCurrentAngles() {
        when(player.getYaw()).thenReturn(45.0F);
        when(player.getPitch()).thenReturn(10.0F);
        assertTrue(ActionExecutor.execute(player, "{\"action\":\"LOOK\"}", null));
        verify(player).setYaw(45.0F);
        verify(player).setPitch(10.0F);
    }

    @Test
    void chatBroadcastsMessage() {
        stubPlayerBasics();
        assertTrue(ActionExecutor.execute(player, "{\"action\":\"CHAT\",\"message\":\"hello world\"}", null));
        verify(playerManager).broadcast(
                org.mockito.ArgumentMatchers.argThat(t ->
                        t.getString().contains("Bob") && t.getString().contains("hello world")),
                eq(false));
    }

    @Test
    void jumpCallsJump() {
        assertTrue(ActionExecutor.execute(player, "{\"action\":\"JUMP\"}", null));
        verify(player).jump();
    }

    @Test
    void crouchTogglesSneakFlag() {
        when(player.isSneaking()).thenReturn(false);
        assertTrue(ActionExecutor.execute(player, "{\"action\":\"CROUCH\"}", null));
        verify(player).setSneaking(true);

        when(player.isSneaking()).thenReturn(true);
        assertTrue(ActionExecutor.execute(player, "{\"action\":\"CROUCH\"}", null));
        verify(player).setSneaking(false);
    }

    @Test
    void dropCallsDropSelectedItem() {
        assertTrue(ActionExecutor.execute(player, "{\"action\":\"DROP\"}", null));
        verify(player).dropSelectedItem(false);
    }

    @Test
    void swapHotbarAcceptsSlots0To8Only() {
        var inventory = mock(net.minecraft.entity.player.PlayerInventory.class);
        when(player.getInventory()).thenReturn(inventory);

        for (int slot : new int[]{0, 8}) {
            assertTrue(ActionExecutor.execute(player, "{\"action\":\"SWAP_HOTBAR\",\"slot\":" + slot + "}", null));
        }
        verify(inventory).setSelectedSlot(0);
        verify(inventory).setSelectedSlot(8);

        assertFalse(ActionExecutor.execute(player, "{\"action\":\"SWAP_HOTBAR\",\"slot\":9}", null),
                "slot 9 超出 0-8 应失败");
        assertFalse(ActionExecutor.execute(player, "{\"action\":\"SWAP_HOTBAR\",\"slot\":-1}", null),
                "slot -1 应失败");
        verify(inventory, never()).setSelectedSlot(9);
        verify(inventory, never()).setSelectedSlot(-1);
    }

    @Test
    void waitAlwaysSucceeds() {
        stubPlayerBasics(); // WAIT 分支的日志会调用 player.getName()
        assertTrue(ActionExecutor.execute(player, "{\"action\":\"WAIT\",\"seconds\":5}", null));
        assertTrue(ActionExecutor.execute(player, "{\"action\":\"WAIT\"}", null));
    }

    @Test
    void useItemIsAnnouncedNotImplemented() {
        stubPlayerBasics();
        assertTrue(ActionExecutor.execute(player, "{\"action\":\"USE_ITEM\"}", null));
        verify(playerManager).broadcast(
                org.mockito.ArgumentMatchers.argThat(t -> t.getString().contains("not yet implemented")),
                eq(false));
    }

    // ---------- 解析失败与未知动作 ----------

    @Test
    void unknownActionTypeFails() {
        assertFalse(ActionExecutor.execute(player, "{\"action\":\"FLY_TO_MOON\"}", null));
    }

    @Test
    void responseWithoutActionFieldFails() {
        assertFalse(ActionExecutor.execute(player, "{\"x\":1,\"y\":2,\"z\":3}", null));
    }

    @Test
    void nonJsonResponseFailsWithoutThrowing() {
        assertFalse(ActionExecutor.execute(player, "I would rather walk than teleport, thank you.", null));
    }

    // ---------- 冷却 ----------

    @Test
    void cooldownBlocksAction() {
        PlayerContext ctx = new PlayerContext("Bob");
        ctx.lastActionTime = System.currentTimeMillis(); // 刚行动过，冷却 2000ms 未过
        assertFalse(ActionExecutor.execute(player, "{\"action\":\"JUMP\"}", ctx),
                "冷却期内应拒绝动作");
        verify(player, never()).jump();
        assertNull(ctx.lastAction, "被拒绝的动作不应写入 lastAction");
    }

    @Test
    void cooldownExpiredAllowsActionAndRecordsIt() {
        PlayerContext ctx = new PlayerContext("Bob");
        ctx.lastActionTime = System.currentTimeMillis() - 5000; // 冷却已过
        assertTrue(ActionExecutor.execute(player, "{\"action\":\"JUMP\"}", ctx));
        verify(player).jump();
        assertEquals("JUMP", ctx.lastAction);
        assertTrue(ctx.lastActionTime > 0);
    }

    // ---------- BREAK_BLOCK / PLACE_BLOCK（参数校验分支） ----------

    @Test
    void breakBlockTooFarFails() {
        when(player.squaredDistanceTo(10.0, 10.0, 10.0)).thenReturn(300.0); // >25（5格）
        assertFalse(ActionExecutor.execute(player, "{\"action\":\"BREAK_BLOCK\",\"x\":10,\"y\":10,\"z\":10}", null));
    }

    @Test
    void breakBlockOnAirFails() {
        stubPlayerBasics();
        when(player.squaredDistanceTo(3.0, 4.0, 5.0)).thenReturn(4.0);
        BlockState air = mock(BlockState.class);
        when(air.isAir()).thenReturn(true);
        when(world.getBlockState(any())).thenReturn(air);

        assertFalse(ActionExecutor.execute(player, "{\"action\":\"BREAK_BLOCK\",\"x\":3,\"y\":4,\"z\":5}", null));
    }

    @Test
    void breakBlockSuccessUsesInteractionManager() throws Exception {
        stubPlayerBasics();
        when(player.squaredDistanceTo(3.0, 4.0, 5.0)).thenReturn(4.0);
        BlockState solid = mock(BlockState.class);
        when(solid.isAir()).thenReturn(false);
        when(world.getBlockState(any())).thenReturn(solid);
        var interactionManager = mock(net.minecraft.server.network.ServerPlayerInteractionManager.class);
        // 1.21.11 中 interactionManager 是 ServerPlayerEntity 的 public final 字段（无 getter），
        // 通过反射注入到 mock 实体上（实例 final 字段允许反射写入）
        java.lang.reflect.Field field = ServerPlayerEntity.class.getField("interactionManager");
        field.setAccessible(true);
        field.set(player, interactionManager);

        assertTrue(ActionExecutor.execute(player, "{\"action\":\"BREAK_BLOCK\",\"x\":3,\"y\":4,\"z\":5}", null));
        verify(interactionManager).tryBreakBlock(net.minecraft.util.math.BlockPos.ofFloored(3, 4, 5));
    }

    @Test
    void placeBlockTooFarFails() {
        when(player.squaredDistanceTo(50.0, 0.0, 0.0)).thenReturn(2500.0);
        assertFalse(ActionExecutor.execute(player, "{\"action\":\"PLACE_BLOCK\",\"x\":50,\"y\":0,\"z\":0}", null));
    }

    @Test
    void placeBlockOnOccupiedPositionFails() {
        stubPlayerBasics();
        when(player.squaredDistanceTo(3.0, 4.0, 5.0)).thenReturn(4.0);
        BlockState solid = mock(BlockState.class);
        when(solid.isAir()).thenReturn(false);
        when(world.getBlockState(any())).thenReturn(solid);

        assertFalse(ActionExecutor.execute(player, "{\"action\":\"PLACE_BLOCK\",\"x\":3,\"y\":4,\"z\":5}", null));
    }

    @Test
    void placeBlockWithEmptyHandFails() {
        stubPlayerBasics();
        when(player.squaredDistanceTo(3.0, 4.0, 5.0)).thenReturn(4.0);
        BlockState air = mock(BlockState.class);
        when(air.isAir()).thenReturn(true);
        when(world.getBlockState(any())).thenReturn(air);
        var emptyStack = mock(net.minecraft.item.ItemStack.class);
        when(emptyStack.isEmpty()).thenReturn(true);
        when(player.getMainHandStack()).thenReturn(emptyStack);

        assertFalse(ActionExecutor.execute(player, "{\"action\":\"PLACE_BLOCK\",\"x\":3,\"y\":4,\"z\":5}", null));
    }

    // ---------- PLACE_BLOCK 成功路径（CODE-REVIEW 遗留：覆盖 Block.getBlockFromItem 注册表查找） ----------

    /** PLACE_BLOCK 成功路径公共桩：目标位空气 + 手持真实物品栈（走真实注册表解析方块）。 */
    private ItemStack stubPlaceableHand(boolean creative) {
        stubPlayerBasics();
        when(player.squaredDistanceTo(3.0, 4.0, 5.0)).thenReturn(4.0);
        BlockState air = mock(BlockState.class);
        when(air.isAir()).thenReturn(true);
        when(world.getBlockState(any())).thenReturn(air);
        // 用真实 ItemStack + 真实注册物品：executePlaceBlock 里的 Block.getBlockFromItem
        // 是未覆盖过的注册表查找分支，mock 会绕过它
        ItemStack stack = new ItemStack(net.minecraft.item.Items.STONE, 64);
        when(player.getMainHandStack()).thenReturn(stack);
        when(player.isCreative()).thenReturn(creative);
        return stack;
    }

    @Test
    void placeBlockSuccessSetsBlockAndConsumesItem() {
        ItemStack stack = stubPlaceableHand(false); // 生存模式：放置后消耗 1 个

        assertTrue(ActionExecutor.execute(player, "{\"action\":\"PLACE_BLOCK\",\"x\":3,\"y\":4,\"z\":5}", null));
        var pos = net.minecraft.util.math.BlockPos.ofFloored(3, 4, 5);
        // 朝向目标方块中心
        verify(player).lookAt(
                eq(net.minecraft.command.argument.EntityAnchorArgumentType.EntityAnchor.FEET),
                eq(pos.toCenterPos()));
        // 目标位被设为手中物品对应的方块（flags=3）
        verify(world).setBlockState(
                eq(pos),
                org.mockito.ArgumentMatchers.argThat(s -> s.getBlock() == net.minecraft.block.Blocks.STONE),
                eq(3));
        assertEquals(63, stack.getCount(), "生存模式放置应消耗 1 个物品");
    }

    @Test
    void placeBlockSuccessInCreativeDoesNotConsumeItem() {
        ItemStack stack = stubPlaceableHand(true); // 创造模式：不消耗

        assertTrue(ActionExecutor.execute(player, "{\"action\":\"PLACE_BLOCK\",\"x\":3,\"y\":4,\"z\":5}", null));
        verify(world).setBlockState(
                eq(net.minecraft.util.math.BlockPos.ofFloored(3, 4, 5)),
                org.mockito.ArgumentMatchers.argThat(s -> s.getBlock() == net.minecraft.block.Blocks.STONE),
                eq(3));
        assertEquals(64, stack.getCount(), "创造模式放置不应消耗物品");
    }

    @Test
    void placeBlockWithNonBlockItemFails() {
        stubPlayerBasics();
        when(player.squaredDistanceTo(3.0, 4.0, 5.0)).thenReturn(4.0);
        BlockState air = mock(BlockState.class);
        when(air.isAir()).thenReturn(true);
        when(world.getBlockState(any())).thenReturn(air);
        // 手持非方块物品（木棍）：getBlockFromItem 返回 AIR，应拒绝放置
        ItemStack stick = new ItemStack(net.minecraft.item.Items.STICK);
        when(player.getMainHandStack()).thenReturn(stick);

        assertFalse(ActionExecutor.execute(player, "{\"action\":\"PLACE_BLOCK\",\"x\":3,\"y\":4,\"z\":5}", null));
        verify(world, never()).setBlockState(any(), any(), org.mockito.ArgumentMatchers.anyInt());
    }

    // ---------- ATTACK ----------

    private Entity stubLivingEntity(String name, double squaredDist, Vec3d eyePos) {
        Entity e = mock(Entity.class);
        when(e.isLiving()).thenReturn(true);
        when(e.getName()).thenReturn(Text.literal(name));
        // executeAttack 用 player.squaredDistanceTo(entity) 测距（接收器是攻击者）
        when(player.squaredDistanceTo(e)).thenReturn(squaredDist);
        when(e.getEyePos()).thenReturn(eyePos);
        return e;
    }

    @Test
    void attackHitsClosestLivingEntityInRange() {
        stubPlayerBasics();
        when(player.getBoundingBox()).thenReturn(new Box(-5, -5, -5, 5, 5, 5));
        Entity zombie = stubLivingEntity("Zombie", 9.0, new Vec3d(1, 2, 3));
        Entity villager = stubLivingEntity("Villager", 16.0, new Vec3d(4, 2, 0));
        Entity item = mock(Entity.class); // 非生物实体应被过滤
        when(item.isLiving()).thenReturn(false);
        when(world.getOtherEntities(any(Entity.class), any(Box.class)))
                .thenReturn(List.<Entity>of(item, villager, zombie));

        assertTrue(ActionExecutor.execute(player, "{\"action\":\"ATTACK\"}", null));
        verify(player).attack(zombie);
    }

    @Test
    void attackRespectsFiveBlockRange() {
        stubPlayerBasics();
        when(player.getBoundingBox()).thenReturn(new Box(-5, -5, -5, 5, 5, 5));
        Entity farAway = stubLivingEntity("Zombie", 36.0, new Vec3d(6, 0, 0)); // > 5 格
        when(world.getOtherEntities(any(Entity.class), any(Box.class))).thenReturn(List.of(farAway));

        assertFalse(ActionExecutor.execute(player, "{\"action\":\"ATTACK\"}", null));
        verify(player, never()).attack(any(Entity.class));
    }

    @Test
    void attackByNameSkipsNonMatchingEntities() {
        stubPlayerBasics();
        when(player.getBoundingBox()).thenReturn(new Box(-5, -5, -5, 5, 5, 5));
        Entity zombie = stubLivingEntity("Zombie", 4.0, new Vec3d(1, 0, 0));
        Entity creeper = stubLivingEntity("Creeper", 1.0, new Vec3d(2, 0, 0));
        when(world.getOtherEntities(any(Entity.class), any(Box.class))).thenReturn(List.of(zombie, creeper));

        assertTrue(ActionExecutor.execute(player, "{\"action\":\"ATTACK\",\"target\":\"Zombie\"}", null));
        verify(player).attack(zombie);
        verify(player, never()).attack(creeper);
    }

    @Test
    void attackByNameFailsWhenNoMatch() {
        stubPlayerBasics();
        when(player.getBoundingBox()).thenReturn(new Box(-5, -5, -5, 5, 5, 5));
        Entity zombie = stubLivingEntity("Zombie", 4.0, new Vec3d(1, 0, 0));
        when(world.getOtherEntities(any(Entity.class), any(Box.class))).thenReturn(List.of(zombie));

        assertFalse(ActionExecutor.execute(player, "{\"action\":\"ATTACK\",\"target\":\"Creeper\"}", null));
        verify(player, never()).attack(any(Entity.class));
    }

    // ---------- FOLLOW ----------

    @Test
    void followStepsTowardTargetKeepingDistance() {
        stubPlayerBasics();
        ServerPlayerEntity alice = mock(ServerPlayerEntity.class);
        when(alice.getName()).thenReturn(Text.literal("Alice"));
        when(alice.getX()).thenReturn(10.0);
        when(alice.getY()).thenReturn(64.0);
        when(alice.getZ()).thenReturn(0.0);
        when(alice.getEyePos()).thenReturn(new Vec3d(10, 65, 0));
        when(world.getPlayers()).thenReturn(List.of(alice));
        when(player.getX()).thenReturn(0.0);
        when(player.getY()).thenReturn(64.0);
        when(player.getZ()).thenReturn(0.0);

        assertTrue(ActionExecutor.execute(player, "{\"action\":\"FOLLOW\",\"target\":\"Alice\",\"distance\":2}", null));
        // dist=10 > 2 → 水平推进到距目标 2 格处（x=8, z=0），Y 对齐目标
        verify(player).setPosition(
                doubleThat(v -> Math.abs(v - 8.0) < 1e-6),
                doubleThat(v -> Math.abs(v - 64.0) < 1e-6),
                doubleThat(v -> Math.abs(v - 0.0) < 1e-6));
    }

    @Test
    void followWithinDistanceDoesNotMove() {
        stubPlayerBasics();
        ServerPlayerEntity alice = mock(ServerPlayerEntity.class);
        when(alice.getName()).thenReturn(Text.literal("Alice"));
        when(alice.getX()).thenReturn(1.0);
        when(alice.getY()).thenReturn(64.0);
        when(alice.getZ()).thenReturn(0.0);
        when(alice.getEyePos()).thenReturn(new Vec3d(1, 65, 0));
        when(world.getPlayers()).thenReturn(List.of(alice));
        when(player.getX()).thenReturn(0.0);
        when(player.getY()).thenReturn(64.0);
        when(player.getZ()).thenReturn(0.0);

        assertTrue(ActionExecutor.execute(player, "{\"action\":\"FOLLOW\",\"target\":\"Alice\"}", null));
        verify(player, never()).setPosition(anyDouble(), anyDouble(), anyDouble());
    }

    @Test
    void followMissingTargetFieldFails() {
        assertFalse(ActionExecutor.execute(player, "{\"action\":\"FOLLOW\",\"distance\":2}", null));
    }

    @Test
    void followUnknownTargetFails() {
        stubPlayerBasics();
        when(world.getPlayers()).thenReturn(List.of());
        assertFalse(ActionExecutor.execute(player, "{\"action\":\"FOLLOW\",\"target\":\"Nobody\"}", null));
    }
}
