package me.thanhtnt2.disconnectum.optimization.monitor;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

import me.thanhtnt2.disconnectum.optimization.config.DisconnectumConfig.Watchdog;
import me.thanhtnt2.disconnectum.optimization.monitor.WatchdogGuard.Decision;

class WatchdogGuardTest {

    private static final Watchdog DEFAULTS = new Watchdog(true, 30, true);

    @Test
    void grantsBoundedGraceWhileMakingProgressAndNotDeadlocked() {
        assertEquals(Decision.GRANT_GRACE,
                WatchdogGuard.evaluate(DEFAULTS, true, false, 65_000L, 60_000L, false, true));
        assertEquals(Decision.GRANT_GRACE,
                WatchdogGuard.evaluate(DEFAULTS, true, false, 89_500L, 60_000L, false, true));
    }

    @Test
    void enforcesHardCapAtMaxTickPlusGrace() {
        assertEquals(Decision.ALLOW_VANILLA,
                WatchdogGuard.evaluate(DEFAULTS, true, false, 90_000L, 60_000L, false, true));
        assertEquals(Decision.ALLOW_VANILLA,
                WatchdogGuard.evaluate(DEFAULTS, true, false, 120_000L, 60_000L, false, true));
    }

    @Test
    void neverMasksDeadlockOrStagnantWait() {
        assertEquals(Decision.FORCE_CRASH_DEADLOCK,
                WatchdogGuard.evaluate(DEFAULTS, true, false, 61_000L, 60_000L, true, true));
        assertEquals(Decision.ALLOW_VANILLA,
                WatchdogGuard.evaluate(DEFAULTS, true, false, 65_000L, 60_000L, false, false));
    }

    @Test
    void respectsMasterSwitchWatchdogDisableAndTt20Deferral() {
        assertEquals(Decision.ALLOW_VANILLA,
                WatchdogGuard.evaluate(DEFAULTS, false, false, 65_000L, 60_000L, false, true));
        assertEquals(Decision.ALLOW_VANILLA,
                WatchdogGuard.evaluate(new Watchdog(false, 30, true), true, false, 65_000L, 60_000L, false, true));
        assertEquals(Decision.ALLOW_VANILLA,
                WatchdogGuard.evaluate(DEFAULTS, true, true, 65_000L, 60_000L, false, true));
        assertEquals(Decision.GRANT_GRACE,
                WatchdogGuard.evaluate(new Watchdog(true, 30, false), true, true, 65_000L, 60_000L, false, true));
    }

    @Test
    void ignoresStallsBelowVanillaThreshold() {
        assertEquals(Decision.ALLOW_VANILLA,
                WatchdogGuard.evaluate(DEFAULTS, true, false, 59_999L, 60_000L, false, true));
        assertEquals(Decision.ALLOW_VANILLA,
                WatchdogGuard.evaluate(DEFAULTS, true, false, 60_000L, 60_000L, false, true));
    }
}
