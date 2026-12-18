package me.thanhtnt2.disconnectum.optimization.throttle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

import me.thanhtnt2.disconnectum.optimization.api.ServerLoadSnapshot;
import me.thanhtnt2.disconnectum.optimization.config.ChunkyMode;
import me.thanhtnt2.disconnectum.optimization.throttle.ChunkyBridge.ChunkyBridgeException;
import me.thanhtnt2.disconnectum.optimization.throttle.ChunkyThrottle.BridgeState;
import me.thanhtnt2.disconnectum.optimization.throttle.ChunkyThrottle.ChunkyOptions;

final class ChunkyThrottleTest {

    private static final String OVERWORLD = "minecraft:overworld";
    private static final ServerLoadSnapshot OVERLOADED = new ServerLoadSnapshot(60.0D, 20.0D, 80.0D, true, 12_000L);
    private static final ServerLoadSnapshot HEALTHY = new ServerLoadSnapshot(18.0D, 0.0D, 22.0D, false, 0L);

    private static final class FakeChunky implements ChunkyControl {
        final Set<String> running = new HashSet<>();
        final Set<String> cancelledOrMissing = new HashSet<>();
        int pauseCalls;
        int resumeCalls;
        boolean failCalls;
        boolean failResumeOnce;

        @Override
        public List<String> runningWorlds() {
            checkFail();
            return List.copyOf(running);
        }

        @Override
        public boolean isRunning(String world) {
            checkFail();
            return running.contains(world);
        }

        @Override
        public boolean pause(String world) {
            checkFail();
            pauseCalls++;
            return running.contains(world);
        }

        @Override
        public boolean resume(String world) {
            checkFail();
            resumeCalls++;
            if (failResumeOnce) {
                return false;
            }
            if (running.contains(world) || cancelledOrMissing.contains(world)) {
                return false;
            }
            running.add(world);
            return true;
        }

        @Override
        public boolean isSavedTaskCancelledOrMissing(String world) {
            checkFail();
            return cancelledOrMissing.contains(world);
        }

        private void checkFail() {
            if (failCalls) {
                throw new ChunkyBridgeException("simulated failure", new IllegalStateException("boom"));
            }
        }
    }

    @Test
    void deduplicatesPausesAndWaitsOutLongWindDownPast15Seconds() {
        FakeChunky chunky = new FakeChunky();
        chunky.running.add(OVERWORLD);
        long[] clock = {1_000_000_000L};
        ChunkyOptions[] opts = {new ChunkyOptions(ChunkyMode.AUTO, 10, 90, 10)};
        ChunkyThrottle throttle = new ChunkyThrottle(() -> true, () -> chunky, () -> opts[0], () -> clock[0], () -> false);

        throttle.handleOverloadBegin(OVERLOADED);
        assertEquals(1, chunky.pauseCalls);
        assertEquals(1, throttle.autoHeldCount());

        // repeated periodic ticks while overloaded and winding down must not re-call pauseTask
        for (int i = 0; i < 5; i++) {
            clock[0] += 1_000_000_000L;
            throttle.handlePeriodicTick(OVERLOADED);
        }
        assertEquals(1, chunky.pauseCalls);

        throttle.handleOverloadEnd(HEALTHY);
        // advance past 8s cooldown while Chunky is STILL winding down for 25 seconds (> 15 retries!)
        clock[0] += 9_000_000_000L;
        for (int sec = 0; sec < 25; sec++) {
            clock[0] += 1_000_000_000L;
            throttle.handlePeriodicTick(HEALTHY);
        }
        assertEquals(0, chunky.resumeCalls);
        assertEquals(List.of(OVERWORLD), throttle.heldWorlds());

        // wind-down finally finishes -> resumes cleanly on the next tick
        chunky.running.remove(OVERWORLD);
        clock[0] += 1_000_000_000L;
        throttle.handlePeriodicTick(HEALTHY);
        assertEquals(1, chunky.resumeCalls);
        assertTrue(chunky.running.contains(OVERWORLD));
        assertTrue(throttle.heldWorlds().isEmpty());
    }

    @Test
    void manualStopStaysStoppedAcrossRecoveryUntilContinueAndMute() {
        FakeChunky chunky = new FakeChunky();
        chunky.running.add(OVERWORLD);
        long[] clock = {1_000_000_000L};
        ChunkyOptions opts = new ChunkyOptions(ChunkyMode.ASK, 10, 90, 10);
        ChunkyThrottle throttle = new ChunkyThrottle(() -> true, () -> chunky, () -> opts, () -> clock[0], () -> false);

        assertEquals(1, throttle.stopRunningTasks());
        assertEquals(1, throttle.manualHeldCount());
        assertEquals(0, throttle.autoHeldCount());

        // wind-down finishes and server recovers -> manual stop MUST stay paused
        chunky.running.remove(OVERWORLD);
        throttle.handleOverloadEnd(HEALTHY);
        clock[0] += 60_000_000_000L;
        throttle.handlePeriodicTick(HEALTHY);
        assertEquals(0, chunky.resumeCalls);
        assertFalse(chunky.running.contains(OVERWORLD));
        assertEquals(1, throttle.manualHeldCount());

        // explicit continue resumes it and mutes warnings
        assertEquals(1, throttle.continueAndMute());
        assertTrue(chunky.running.contains(OVERWORLD));
        assertTrue(throttle.isMutedNow());
        assertTrue(throttle.heldWorlds().isEmpty());
    }

    @Test
    void detectsManualCancelWithoutRetrySpam() {
        FakeChunky chunky = new FakeChunky();
        chunky.running.add(OVERWORLD);
        long[] clock = {1_000_000_000L};
        ChunkyOptions opts = new ChunkyOptions(ChunkyMode.AUTO, 10, 90, 10);
        ChunkyThrottle throttle = new ChunkyThrottle(() -> true, () -> chunky, () -> opts, () -> clock[0], () -> false);

        throttle.handleOverloadBegin(OVERLOADED);
        throttle.handleOverloadEnd(HEALTHY);

        // player runs /chunky cancel while held
        chunky.running.remove(OVERWORLD);
        chunky.cancelledOrMissing.add(OVERWORLD);

        clock[0] += 10_000_000_000L;
        throttle.handlePeriodicTick(HEALTHY);
        assertEquals(0, chunky.resumeCalls);
        assertTrue(throttle.heldWorlds().isEmpty());
    }

    @Test
    void adaptiveBackoffEscalatesOnRapidReOverloadAndDecaysWhenStable() {
        FakeChunky chunky = new FakeChunky();
        chunky.running.add(OVERWORLD);
        long[] clock = {1_000_000_000L};
        ChunkyOptions opts = new ChunkyOptions(ChunkyMode.AUTO, 10, 90, 10);
        ChunkyThrottle throttle = new ChunkyThrottle(() -> true, () -> chunky, () -> opts, () -> clock[0], () -> false);

        // cycle 1: 8s cooldown
        throttle.handleOverloadBegin(OVERLOADED);
        assertEquals(0, throttle.backoffStep());
        chunky.running.remove(OVERWORLD);
        throttle.handleOverloadEnd(HEALTHY);
        clock[0] += 5_000_000_000L;
        throttle.handlePeriodicTick(HEALTHY);
        assertFalse(chunky.running.contains(OVERWORLD));
        clock[0] += 4_000_000_000L;
        throttle.handlePeriodicTick(HEALTHY);
        assertTrue(chunky.running.contains(OVERWORLD));

        // rapid re-overload 5s later -> escalates to 15s (step 1)
        clock[0] += 5_000_000_000L;
        throttle.handleOverloadBegin(OVERLOADED);
        assertEquals(1, throttle.backoffStep());
        assertEquals(15L, throttle.currentCooldownSeconds());
        chunky.running.remove(OVERWORLD);
        throttle.handleOverloadEnd(HEALTHY);
        clock[0] += 10_000_000_000L;
        throttle.handlePeriodicTick(HEALTHY);
        assertFalse(chunky.running.contains(OVERWORLD));
        clock[0] += 6_000_000_000L;
        throttle.handlePeriodicTick(HEALTHY);
        assertTrue(chunky.running.contains(OVERWORLD));

        // rapid re-overload again -> escalates to 30s (step 2)
        clock[0] += 5_000_000_000L;
        throttle.handleOverloadBegin(OVERLOADED);
        assertEquals(2, throttle.backoffStep());
        assertEquals(30L, throttle.currentCooldownSeconds());
        chunky.running.remove(OVERWORLD);
        throttle.handleOverloadEnd(HEALTHY);
        clock[0] += 31_000_000_000L;
        throttle.handlePeriodicTick(HEALTHY);
        assertTrue(chunky.running.contains(OVERWORLD));

        // 60s of stable running decays backoff back to 8s (step 0)
        clock[0] += 61_000_000_000L;
        throttle.handlePeriodicTick(HEALTHY);
        assertEquals(0, throttle.backoffStep());
        assertEquals(8L, throttle.currentCooldownSeconds());
    }

    @Test
    void modeOffAndReleaseAllFinishWindDownAndResumeAutoHeld() {
        FakeChunky chunky = new FakeChunky();
        chunky.running.add(OVERWORLD);
        long[] clock = {1_000_000_000L};
        ChunkyOptions[] opts = {new ChunkyOptions(ChunkyMode.AUTO, 10, 90, 10)};
        ChunkyThrottle throttle = new ChunkyThrottle(() -> true, () -> chunky, () -> opts[0], () -> clock[0], () -> false);

        throttle.handleOverloadBegin(OVERLOADED);
        assertEquals(1, throttle.autoHeldCount());

        // switch mode to OFF while still winding down
        opts[0] = new ChunkyOptions(ChunkyMode.OFF, 10, 90, 10);
        throttle.handlePeriodicTick(OVERLOADED);
        assertTrue(throttle.hasPendingReleases());
        assertEquals(0, chunky.resumeCalls);

        // wind-down finishes -> resumes on tickPendingReleases even when mod disabled
        chunky.running.remove(OVERWORLD);
        throttle.tickPendingReleases();
        assertTrue(chunky.running.contains(OVERWORLD));
        assertFalse(throttle.hasPendingReleases());
    }

    @Test
    void resetsBridgeStateAndFailuresOnServerStopped() {
        FakeChunky chunky = new FakeChunky();
        chunky.failCalls = true;
        ChunkyOptions opts = new ChunkyOptions(ChunkyMode.AUTO, 10, 90, 10);
        ChunkyThrottle throttle = new ChunkyThrottle(() -> true, () -> chunky, () -> opts, System::nanoTime, () -> false);

        for (int i = 0; i < 3; i++) {
            assertEquals(-1, throttle.runningTaskCount());
        }
        assertEquals(BridgeState.DISABLED_AFTER_ERRORS, throttle.bridgeState());

        throttle.onServerStopped();
        assertEquals(BridgeState.NOT_CHECKED, throttle.bridgeState());
        chunky.failCalls = false;
        assertEquals(0, throttle.runningTaskCount());
        assertEquals(BridgeState.READY, throttle.bridgeState());
    }

    @Test
    void stopRunningTasksPinsAlreadyAutoHeldWorldAndDetectsManualContinue() {
        FakeChunky chunky = new FakeChunky();
        chunky.running.add(OVERWORLD);
        long[] clock = {1_000_000_000L};
        ChunkyOptions opts = new ChunkyOptions(ChunkyMode.AUTO, 10, 90, 10);
        ChunkyThrottle throttle = new ChunkyThrottle(() -> true, () -> chunky, () -> opts, () -> clock[0], () -> false);

        throttle.handleOverloadBegin(OVERLOADED);
        chunky.running.remove(OVERWORLD);
        throttle.handleOverloadEnd(HEALTHY);
        throttle.handlePeriodicTick(HEALTHY); // polls wind-down completion during cooldown

        // user runs /disconnectum chunky stop while auto-held world is waiting on cooldown
        assertEquals(1, throttle.stopRunningTasks());
        assertEquals(1, throttle.manualHeldCount());
        assertEquals(0, throttle.autoHeldCount());

        // cooldown passes -> stays paused because it's pinned manual
        clock[0] += 20_000_000_000L;
        throttle.handlePeriodicTick(HEALTHY);
        assertEquals(0, chunky.resumeCalls);
        assertEquals(1, throttle.manualHeldCount());

        // user runs /chunky continue directly -> Chunky becomes active again -> Disconnectum drops tracking
        chunky.running.add(OVERWORLD);
        clock[0] += 1_000_000_000L;
        throttle.handlePeriodicTick(HEALTHY);
        assertTrue(throttle.heldWorlds().isEmpty());
    }

    @Test
    void skipsResumeAttemptWhileServerIsStalling() {
        FakeChunky chunky = new FakeChunky();
        chunky.running.add(OVERWORLD);
        long[] clock = {1_000_000_000L};
        boolean[] stalled = {true};
        ChunkyOptions opts = new ChunkyOptions(ChunkyMode.AUTO, 10, 90, 10);
        ChunkyThrottle throttle = new ChunkyThrottle(
                () -> true, () -> chunky, () -> opts, () -> clock[0], () -> stalled[0]);

        throttle.handleOverloadBegin(OVERLOADED);
        chunky.running.remove(OVERWORLD);
        throttle.handleOverloadEnd(HEALTHY);

        clock[0] += 10_000_000_000L;
        for (int i = 0; i < 20; i++) {
            clock[0] += 1_000_000_000L;
            throttle.handlePeriodicTick(HEALTHY);
        }
        assertEquals(0, chunky.resumeCalls);
        assertEquals(1, throttle.autoHeldCount());

        stalled[0] = false;
        clock[0] += 1_000_000_000L;
        throttle.handlePeriodicTick(HEALTHY);
        assertEquals(1, chunky.resumeCalls);
        assertTrue(throttle.heldWorlds().isEmpty());
    }
}
