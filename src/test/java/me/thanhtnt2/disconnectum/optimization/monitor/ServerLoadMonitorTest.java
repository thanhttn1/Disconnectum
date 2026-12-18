package me.thanhtnt2.disconnectum.optimization.monitor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import me.thanhtnt2.disconnectum.optimization.config.DisconnectumConfig.Monitor;
import me.thanhtnt2.disconnectum.optimization.monitor.ServerLoadMonitor.Transition;

class ServerLoadMonitorTest {

    private static final Monitor CONFIG = new Monitor(45.0, 35.0, 15.0, 3.0, 0.1, 1500.0, 40, 3000, 2000, 30);
    private final ServerLoadMonitor monitor = ServerLoadMonitor.INSTANCE;
    private long now;

    @BeforeEach
    void resetMonitor() {
        monitor.reset();
        now = -5_000_000_000L;
    }

    private Transition tick(double workMillis, double loopMillis) {
        return tick(workMillis, loopMillis, 50_000_000L, false, false);
    }

    private Transition tick(double workMillis, double loopMillis, long targetTickNanos,
                            boolean pausedGap, boolean sprinting) {
        long start = now;
        monitor.onTickStart(start, CONFIG, targetTickNanos, pausedGap, sprinting);
        Transition transition = monitor.onTickEnd(start + (long) (workMillis * 1e6), CONFIG);
        now = start + (long) (loopMillis * 1e6);
        return transition;
    }

    private int ticksUntil(Transition wanted, double workMillis, double loopMillis, int limit) {
        for (int i = 1; i <= limit; i++) {
            if (tick(workMillis, loopMillis) == wanted) {
                return i;
            }
        }
        return -1;
    }

    @Test
    void healthyServerNeverCountsAsOverloaded() {
        assertEquals(-1, ticksUntil(Transition.ENTERED_OVERLOAD, 20, 50, 500));
        assertFalse(monitor.snapshot().overloaded());
        assertEquals(0L, monitor.recentStallMillis(15_000L, now));
    }

    @Test
    void slowTicksEnterAndCalmTicksLeaveOverload() {
        assertTrue(ticksUntil(Transition.ENTERED_OVERLOAD, 90, 90, 100) > 0);
        assertTrue(monitor.snapshot().overloaded());
        assertTrue(ticksUntil(Transition.LEFT_OVERLOAD, 20, 50, 2000) > 0);
        assertFalse(monitor.snapshot().overloaded());
    }

    @Test
    void lagBetweenTicksAloneIsDetected() {
        assertTrue(ticksUntil(Transition.ENTERED_OVERLOAD, 10, 90, 100) > 0);
    }

    @Test
    void unpausedInterTickStallAboveCapStillTriggersOverload() {
        // regression for 1.1.0 blindspot: 25ms tick + 2100ms runAllTasks() was dropped above lagSampleCapMillis=2000
        tick(25, 2125);
        Transition second = tick(25, 2125);
        assertEquals(Transition.ENTERED_OVERLOAD, second);
        assertTrue(monitor.snapshot().overloaded());
        assertTrue(monitor.snapshot().smoothedLagMillis() >= 15.0);
    }

    @Test
    void singleSpikeEntersOverloadImmediately() {
        assertEquals(Transition.ENTERED_OVERLOAD, tick(2000, 2000));
    }

    @Test
    void symmetricTimerJitterDoesNotLookLikeLag() {
        for (int i = 0; i < 400; i++) {
            assertEquals(Transition.NONE, tick(10, i % 2 == 0 ? 35 : 65));
        }
        assertTrue(monitor.snapshot().smoothedLagMillis() < 3.0);
    }

    @Test
    void catchUpTicksNeverPoisonLagNegative() {
        for (int i = 0; i < 50; i++) {
            tick(10, 15);
        }
        assertEquals(0.0D, monitor.snapshot().smoothedLagMillis());
        assertTrue(ticksUntil(Transition.ENTERED_OVERLOAD, 10, 90, 20) > 0);
    }

    @Test
    void pausedGapIsIgnoredWhileUnpausedGapIsCaught() {
        tick(10, 50);
        now += 60_000_000_000L;
        tick(10, 50, 50_000_000L, true, false);
        assertTrue(monitor.snapshot().smoothedLagMillis() < 1.0);
        assertFalse(monitor.snapshot().overloaded());
    }

    @Test
    void customTickRateDoesNotTriggerFalseLag() {
        // /tick rate 10 -> 100ms per tick
        long target10Tps = 100_000_000L;
        for (int i = 0; i < 100; i++) {
            assertEquals(Transition.NONE, tick(20, 100, target10Tps, false, false));
        }
        assertFalse(monitor.snapshot().overloaded());
    }

    @Test
    void recentStallMillisCapturesAutosaveMultiTickAndOverlappingHiccupsWithoutDoubleCount() {
        // 16s inter-tick gap (saveEverything / runAllTasks) followed by a normal 15ms tick
        tick(20, 16_020);
        long tickStart = now;
        monitor.onTickStart(tickStart, CONFIG, 50_000_000L, false, false);
        long checkAt = tickStart + 15_000_000L;
        long stall = monitor.recentStallMillis(16_500L, checkAt);
        assertTrue(stall >= 15_900L && stall <= 16_500L, "expected ~16000ms stall, got " + stall);
        monitor.onTickEnd(checkAt, CONFIG);

        // overlapping JVM hiccup over the same interval must not double-count
        monitor.recordJvmHiccup(16_000L, tickStart);
        long deduped = monitor.recentStallMillis(16_500L, checkAt);
        assertTrue(deduped <= 16_500L, "union should clamp without double counting: " + deduped);
    }

    @Test
    void recentStallMillisAccumulatesMultiTickSlowdown() {
        for (int i = 0; i < 4; i++) {
            tick(4_000, 4_000);
        }
        long stall = monitor.recentStallMillis(16_500L, now);
        assertTrue(stall >= 15_500L, "expected ~16000ms from 4x4s ticks, got " + stall);
    }

    @Test
    void startupGraceHoldsOverloadForItsWholeDuration() {
        assertEquals(Transition.ENTERED_OVERLOAD, monitor.beginStartupGrace(now, 30_000));
        int ticks = ticksUntil(Transition.LEFT_OVERLOAD, 10, 50, 2000);
        assertTrue(Math.abs(ticks - 600) <= 2, "released after " + ticks + " ticks");
    }

    @Test
    void resetClearsDiagnosticsCountersToo() {
        tick(2000, 2000);
        assertEquals(1, monitor.overloadEntries());
        assertEquals(1, monitor.ticksObserved());
        monitor.reset();
        assertEquals(0, monitor.overloadEntries());
        assertEquals(0, monitor.ticksObserved());
        assertEquals(0.0D, monitor.lastTickMillis());
        assertEquals(0L, monitor.recentStallMillis(15_000L, now));
    }
}
