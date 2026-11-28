package me.thanhtnt2.disconnectum.optimization.network;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

import me.thanhtnt2.disconnectum.optimization.config.DisconnectumConfig.KeepAlive;
import me.thanhtnt2.disconnectum.optimization.network.KeepAliveGuard.Verdict;

class KeepAliveGuardTest {

    private static final KeepAlive DEFAULTS = new KeepAlive(true, true, 3000, false, 0);

    @Test
    void ownerIsAlwaysForgiven() {
        assertEquals(Verdict.FORGIVE_OWNER, KeepAliveGuard.evaluate(DEFAULTS, true, 0.0, 16_000));
    }

    @Test
    void tickCoveringTheWholeWaitIsForgiven() {
        assertEquals(Verdict.FORGIVE_STALL, KeepAliveGuard.evaluate(DEFAULTS, false, 20_000.0, 20_000));
    }

    @Test
    void shortTickMeansTheClientReallyWentSilent() {
        assertEquals(Verdict.DISCONNECT, KeepAliveGuard.evaluate(DEFAULTS, false, 50.0, 16_000));
    }

    @Test
    void longTickThatOnlyCoversPartOfTheWaitIsNotForgiven() {
        // Ticks completed (and drained replies) during the first 12 s, so the silence is real.
        assertEquals(Verdict.DISCONNECT, KeepAliveGuard.evaluate(DEFAULTS, false, 4_000.0, 16_000));
    }

    @Test
    void optionsCanSwitchEveryRuleOff() {
        KeepAlive allOff = new KeepAlive(false, false, 3000, false, 0);
        assertEquals(Verdict.DISCONNECT, KeepAliveGuard.evaluate(allOff, true, 20_000.0, 20_000));
    }
}
