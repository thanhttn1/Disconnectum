package me.thanhtnt2.disconnectum.optimization.throttle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;

import me.thanhtnt2.disconnectum.optimization.config.DisconnectumConfig;

final class WorkerThreadGovernorTest {

    private static Thread startDummyThread(String name, int priority, CountDownLatch release) throws InterruptedException {
        CountDownLatch started = new CountDownLatch(1);
        Thread thread = new Thread(() -> {
            started.countDown();
            try {
                release.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        }, name);
        thread.setDaemon(true);
        thread.setPriority(priority);
        thread.start();
        assertTrue(started.await(5, TimeUnit.SECONDS));
        return thread;
    }

    @Test
    void lowersOnlyMatchingPrefixAndClampsBelowServerPriority() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        Thread chunkyThread = startDummyThread("Chunky-test-world Thread", 5, release);
        Thread pathfinder = startDummyThread("Minecolonies Pathfinding Worker #99", 5, release);
        try {
            // simulates ModernFix IntegratedServer at priority 4 with requested worker priority 4
            WorkerThreadGovernor governor = new WorkerThreadGovernor(() -> false, () -> 4);
            int lowered = governor.sweep(true, 4, List.of("Chunky-"), false, false, false);

            assertEquals(1, lowered);
            assertEquals(3, chunkyThread.getPriority());
            assertEquals(3, governor.lastEffectivePriority());
            assertEquals(5, pathfinder.getPriority());
            assertEquals(1, governor.loweredThreadCount());

            governor.restoreAll();
            assertEquals(5, chunkyThread.getPriority());
            assertEquals(0, governor.loweredThreadCount());
        } finally {
            release.countDown();
            chunkyThread.join(2000);
            pathfinder.join(2000);
        }
    }

    @Test
    void defersMainWorkersToThreadTweakUnlessOverridden() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        Thread mainWorker = startDummyThread("Worker-Main-Test-77", 5, release);
        try {
            WorkerThreadGovernor governor = new WorkerThreadGovernor(() -> true, () -> 5);

            int lowered = governor.sweep(true, 3, List.of("Worker-Main-"), false, false, true);
            assertEquals(0, lowered);
            assertTrue(governor.isDeferredToThreadTweak());
            assertEquals(5, mainWorker.getPriority());

            // shorter matching prefix like "Worker-" is also deferred to ThreadTweak
            int loweredShort = governor.sweep(true, 3, List.of("Worker-"), false, false, true);
            assertEquals(0, loweredShort);
            assertTrue(governor.isDeferredToThreadTweak());
            assertEquals(5, mainWorker.getPriority());

            int forced = governor.sweep(true, 3, List.of("Worker-Main-"), false, true, true);
            assertEquals(1, forced);
            assertFalse(governor.isDeferredToThreadTweak());
            assertEquals(3, mainWorker.getPriority());
            governor.restoreAll();
        } finally {
            release.countDown();
            mainWorker.join(2000);
        }
    }

    @Test
    void restoresThreadsWhenPrefixRemovedOrOverloadEnds() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        Thread mainWorker = startDummyThread("Worker-Main-Test-88", 5, release);
        Thread chunkyThread = startDummyThread("Chunky-test-reload Thread", 5, release);
        try {
            WorkerThreadGovernor governor = new WorkerThreadGovernor(() -> false, () -> 5);

            // overload-only Worker-Main- lowering
            governor.sweep(true, 3, List.of("Chunky-"), true, false, true);
            assertEquals(3, mainWorker.getPriority());
            assertEquals(3, chunkyThread.getPriority());
            assertEquals(2, governor.loweredThreadCount());

            // overload ends -> Worker-Main- restored immediately, Chunky- stays lowered
            governor.sweep(true, 3, List.of("Chunky-"), true, false, false);
            assertEquals(5, mainWorker.getPriority());
            assertEquals(3, chunkyThread.getPriority());
            assertEquals(1, governor.loweredThreadCount());

            // prefix removed on config reload -> Chunky- restored
            governor.sweep(true, 3, List.of("OtherPrefix-"), false, false, false);
            assertEquals(5, chunkyThread.getPriority());
            assertEquals(0, governor.loweredThreadCount());
        } finally {
            release.countDown();
            mainWorker.join(2000);
            chunkyThread.join(2000);
        }
    }

    @Test
    void prunesDeadThreadsBeforeCounting() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        Thread ephemeral = startDummyThread("Chunky-ephemeral Thread", 5, release);
        WorkerThreadGovernor governor = new WorkerThreadGovernor(() -> false, () -> 5);

        governor.sweep(true, 3, List.of("Chunky-"), false, false, false);
        assertEquals(1, governor.loweredThreadCount());

        release.countDown();
        ephemeral.join(2000);
        assertFalse(ephemeral.isAlive());
        assertEquals(0, governor.loweredThreadCount());
    }

    @Test
    void configThreadsOverloadRespectsFlagsAndActiveSwitch() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        Thread worker = startDummyThread("Worker-Main-Cfg-1", 5, release);
        try {
            WorkerThreadGovernor governor = new WorkerThreadGovernor(() -> false, () -> 5);
            DisconnectumConfig.Threads cfg = new DisconnectumConfig.Threads(
                    true, 3, 100, List.of("Chunky-"), true, false);

            governor.sweep(cfg, true, false);
            assertEquals(5, worker.getPriority());

            governor.sweep(cfg, true, true);
            assertEquals(3, worker.getPriority());

            governor.sweep(cfg, false, true);
            assertEquals(5, worker.getPriority());
        } finally {
            release.countDown();
            worker.join(2000);
        }
    }
}
