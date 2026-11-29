package com.example.carpetai.entity;

import com.example.carpetai.config.ModConfig;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 任务队列（busy 标志/全局并发上限/线程池生命周期）纯逻辑测试。 */
class TaskQueueTest {

    @TempDir
    static Path tempDir;

    private final AtomicReference<Throwable> workerError = new AtomicReference<>(null);

    @BeforeAll
    static void initConfig() {
        ModConfig.resetForTest(tempDir.resolve("config.json"));
        ModConfig.load();
    }

    @BeforeEach
    void resetState() {
        ModConfig cfg = ModConfig.load();
        cfg.maxConcurrentTasks = 3;
        TaskQueue.remove("Bob");
        TaskQueue.remove("Alice");
        workerError.set(null);
    }

    @AfterEach
    void cleanup() throws InterruptedException {
        // 每个用例结束时关闭线程池，确保用例间互不干扰（下次 submit 会惰性重建）
        TaskQueue.shutdown();
        TaskQueue.remove("Bob");
        TaskQueue.remove("Alice");
    }

    /** worker 任务体内等待任务真正结束后再由任务自身负责释放 busy（与生产约定一致）。 */
    private Runnable blockingTask(CountDownLatch started, CountDownLatch finish, String name) {
        return () -> {
            try {
                started.countDown();
                try {
                    if (!finish.await(10, TimeUnit.SECONDS)) {
                        workerError.set(new AssertionError("finish latch timeout in worker"));
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            } catch (Throwable t) {
                workerError.set(t);
            } finally {
                TaskQueue.release(name);
            }
        };
    }

    private static void awaitBusyFalse(PlayerContext ctx) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 10000;
        while (ctx.isBusy) {
            assertTrue(System.currentTimeMillis() < deadline, "等待 busy 释放超时");
            Thread.sleep(10);
        }
    }

    /** 反射读取 TaskQueue 的私有 activeTasks 计数，等待其归零（仅测试用）。 */
    private static void awaitActiveTasksZero() throws Exception {
        var f = TaskQueue.class.getDeclaredField("activeTasks");
        f.setAccessible(true);
        var counter = (java.util.concurrent.atomic.AtomicInteger) f.get(null);
        long deadline = System.currentTimeMillis() + 10000;
        while (counter.get() != 0) {
            assertTrue(System.currentTimeMillis() < deadline, "等待 activeTasks 归零超时");
            Thread.sleep(10);
        }
    }

    @Test
    void submitRunsTaskOnNamedWorkerAndReleaseResetsBusy() throws Exception {
        AtomicBoolean ran = new AtomicBoolean(false);
        AtomicReference<String> threadName = new AtomicReference<>("");
        CountDownLatch done = new CountDownLatch(1);

        assertTrue(TaskQueue.submit("Bob", () -> {
            try {
                threadName.set(Thread.currentThread().getName());
                ran.set(true);
            } finally {
                TaskQueue.release("Bob");
                done.countDown();
            }
        }));
        assertTrue(done.await(10, TimeUnit.SECONDS), "任务应在超时前执行完");
        assertTrue(ran.get());
        assertTrue(threadName.get().startsWith("CarpetAI-Worker-"),
                "工作线程应被命名，实际: " + threadName.get());
        assertNull(workerError.get());
        awaitBusyFalse(TaskQueue.get("Bob"));
    }

    @Test
    void busyFlagBlocksSecondSubmitForSameBot() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch finish = new CountDownLatch(1);

        assertTrue(TaskQueue.submit("Bob", blockingTask(started, finish, "Bob")));
        assertTrue(started.await(10, TimeUnit.SECONDS));
        assertTrue(TaskQueue.get("Bob").isBusy, "任务运行中 busy 应为 true");
        // 同一假人任务未结束 → 拒绝第二次提交
        assertFalse(TaskQueue.submit("Bob", () -> {}), "同假人并发任务应被拒绝");

        finish.countDown();
        awaitBusyFalse(TaskQueue.get("Bob"));
        // busy 释放后可以再次提交
        assertTrue(TaskQueue.submit("Bob", () -> TaskQueue.release("Bob")));
    }

    @Test
    void globalConcurrencyLimitRejectsOtherBots() throws Exception {
        ModConfig.load().maxConcurrentTasks = 1;

        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch finish = new CountDownLatch(1);
        assertTrue(TaskQueue.submit("Bob", blockingTask(started, finish, "Bob")));
        assertTrue(started.await(10, TimeUnit.SECONDS));

        assertFalse(TaskQueue.submit("Alice", () -> {}),
                "全局上限=1 时另一假人任务应被拒绝");

        finish.countDown();
        awaitBusyFalse(TaskQueue.get("Bob"));
        // 生产流程中 busy 由主线程回调释放（晚于 worker 的计数递减）；测试任务则在
        // worker 内自行 release，busy=false 与 activeTasks 归零之间存在窗口，
        // 需等计数归零再提交，避免误报（计数为 TaskQueue 私有，测试用反射读取）
        awaitActiveTasksZero();
        // 上限腾出后 Alice 可提交
        assertTrue(TaskQueue.submit("Alice", () -> TaskQueue.release("Alice")));
    }

    @Test
    void maxConcurrentTasksBelowOneStillAcceptsOneTask() throws Exception {
        // 配置为 0/负数时：线程池侧 clamp 到 1，提交侧必须一致。
        // （修复前 submit 用原始值比较，0 会拒绝一切任务，与 newExecutor 的
        //   Math.max(1, ...) 语义互相矛盾）
        ModConfig.load().maxConcurrentTasks = 0;
        CountDownLatch done = new CountDownLatch(1);
        assertTrue(TaskQueue.submit("Bob", () -> {
            try {
                TaskQueue.release("Bob");
            } finally {
                done.countDown();
            }
        }), "maxConcurrentTasks<=0 应等价于 1，而非拒绝全部任务");
        assertTrue(done.await(10, TimeUnit.SECONDS), "任务应在超时前执行完");
        awaitBusyFalse(TaskQueue.get("Bob"));
    }

    @Test
    void submitAfterShutdownLazilyRebuildsPool() throws Exception {
        // P1-6 回归：线程池 shutdown 后 submit 应惰性重建，而不是永远 Rejected
        CountDownLatch done = new CountDownLatch(1);
        TaskQueue.shutdown();
        assertTrue(TaskQueue.submit("Bob", () -> {
            try {
                TaskQueue.release("Bob");
            } finally {
                done.countDown();
            }
        }), "shutdown 后 submit 应成功（惰性重建线程池）");
        assertTrue(done.await(10, TimeUnit.SECONDS), "重建后任务应执行");
        awaitBusyFalse(TaskQueue.get("Bob"));
    }

    @Test
    void ensureRunningResetsOrphanedBusyFlags() {
        PlayerContext ctx = TaskQueue.getOrCreate("Bob");
        ctx.isBusy = true;
        TaskQueue.shutdown();
        TaskQueue.ensureRunning();
        assertFalse(ctx.isBusy, "线程池重建后应复位上一任服务器遗留的 busy 标志");
    }

    @Test
    void removeClearsContextAndReleaseIsNoopForUnknownBot() {
        TaskQueue.getOrCreate("Alice");
        TaskQueue.remove("Alice");
        assertNull(TaskQueue.get("Alice"));
        // 对不存在的假人 release 不应抛异常
        TaskQueue.release("Ghost");
    }

    @Test
    void getOrCreateReturnsSameInstancePerBot() {
        PlayerContext a = TaskQueue.getOrCreate("Bob");
        PlayerContext b = TaskQueue.getOrCreate("Bob");
        assertTrue(a == b);
        assertEquals("Bob", a.playerName);
    }
}
