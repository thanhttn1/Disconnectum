package me.thanhtnt2.disconnectum.optimization.monitor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import me.thanhtnt2.disconnectum.optimization.config.DisconnectumConfig.Monitor;
import me.thanhtnt2.disconnectum.optimization.monitor.ServerLoadMonitor.Transition;

/** Drives the monitor with a fake clock; the clock starts negative on purpose, like System.nanoTime() may. */
class ServerLoadMonitorTest {

    private static final Monitor CONFIG = new Monitor(45.0, 35.0, 15.0, 3.0, 0.1, 1500.0, 40, 3000, 2000, 30);
    private final ServerLoadMonitor monitor = ServerLoadMonitor.INSTANCE;
    private long now;

    @BeforeEach
    void resetMonitor() {
        monitor.reset();
        now = -5_000_000_000L;
    }

    /** Runs one tick that works for {@code workMillis} and whose start is {@code loopMillis} after the previous one. */
    private Transition tick(double workMillis, double loopMillis) {
        long start = now;
        monitor.onTickStart(start, CONFIG);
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
    void singleSpikeEntersOverloadImmediately() {
        assertEquals(Transition.ENTERED_OVERLOAD, tick(2000, 2000));
    }

    @Test
    void symmetricTimerJitterDoesNotLookLikeLag() {
        // Loops alternate 35 ms and 65 ms: average exactly on schedule, as with a coarse sleep timer.
        for (int i = 0; i < 400; i++) {
            assertEquals(Transition.NONE, tick(10, i % 2 == 0 ? 35 : 65));
        }
        assertTrue(monitor.snapshot().smoothedLagMillis() < 15.0);
    }

    @Test
    void hugeGapBetweenTicksIsTreatedAsAPause() {
        tick(10, 50);
        tick(10, 60_000);
        tick(10, 50);
        assertTrue(monitor.snapshot().smoothedLagMillis() < 1.0);
    }

    @Test
    void startupGraceHoldsOverloadForItsWholeDuration() {
        assertEquals(Transition.ENTERED_OVERLOAD, monitor.beginStartupGrace(now, 30_000));
        int ticks = ticksUntil(Transition.LEFT_OVERLOAD, 10, 50, 2000);
        // 30 s at 20 ticks per second, give or take the tick in which the hold expires.
        assertTrue(Math.abs(ticks - 600) <= 2, "released after " + ticks + " ticks");
    }

    @Test
    void counterTracksOverloadPeriods() {
        int before = monitor.overloadEntries();
        tick(2000, 2000);
        assertEquals(before + 1, monitor.overloadEntries());
        assertTrue(monitor.ticksObserved() > 0);
    }
}
