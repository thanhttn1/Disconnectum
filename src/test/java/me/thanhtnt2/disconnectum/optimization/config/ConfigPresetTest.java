package me.thanhtnt2.disconnectum.optimization.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class ConfigPresetTest {

    @Test
    void exitThresholdsNeverExceedEnterThresholds() {
        for (ConfigPreset preset : ConfigPreset.values()) {
            ConfigPreset.Values values = preset.settings();
            assertTrue(values.exitTickMillis() <= values.enterTickMillis(), preset + " tick");
            assertTrue(values.exitLagMillis() <= values.enterLagMillis(), preset + " lag");
        }
    }

    @Test
    void presetsAreFoundByTheirCommandName() {
        for (ConfigPreset preset : ConfigPreset.values()) {
            assertEquals(preset, ConfigPreset.byName(preset.commandName()).orElseThrow());
        }
        assertTrue(ConfigPreset.byName("nonsense").isEmpty());
    }

    @Test
    void onlyTheOffPresetDisablesEverything() {
        for (ConfigPreset preset : ConfigPreset.values()) {
            ConfigPreset.Values v = preset.settings();
            boolean expected = preset != ConfigPreset.OFF;
            assertEquals(expected, v.enabled(), preset + " enabled");
            assertEquals(expected, v.threadsEnabled(), preset + " threadsEnabled");
            assertEquals(expected, v.forgiveServerStalls(), preset + " forgiveServerStalls");
            assertEquals(expected, v.offTickHeartbeat(), preset + " offTickHeartbeat");
            assertEquals(expected, v.watchdogEnabled(), preset + " watchdogEnabled");
            assertEquals(expected, v.mineColoniesEnabled(), preset + " mineColoniesEnabled");
            assertEquals(expected, v.hiccupMeter(), preset + " hiccupMeter");
        }
        assertEquals(0, ConfigPreset.OFF.settings().watchdogGraceSeconds());
        assertEquals(ChunkyMode.OFF, ConfigPreset.OFF.settings().chunkyMode());
    }

    @Test
    void balancedKeepsAskModeAndStrictUsesAuto() {
        assertEquals(ChunkyMode.ASK, ConfigPreset.RELAXED.settings().chunkyMode());
        assertEquals(ChunkyMode.ASK, ConfigPreset.BALANCED.settings().chunkyMode());
        assertEquals(ChunkyMode.AUTO, ConfigPreset.STRICT.settings().chunkyMode());
    }

    @Test
    void configDefaultsMatchBalancedCoreDecisions() {
        DisconnectumConfig.Snapshot defaults = DisconnectumConfig.get();
        assertTrue(defaults.enabled());
        assertEquals(ChunkyMode.ASK, defaults.chunky().mode());
        assertTrue(defaults.keepAlive().offTickHeartbeat());
        assertEquals(60, defaults.keepAlive().maxStallGraceSeconds());
        assertTrue(defaults.watchdog().enabled());
        assertEquals(30, defaults.watchdog().graceSeconds());
        assertTrue(defaults.mineColonies().enabled());
        assertEquals(1.0D, defaults.mineColonies().maxSlownessFactorWhileOverloaded());
        assertEquals(java.util.List.of("Chunky-"), defaults.threads().namePrefixes());
        assertFalse(defaults.threads().lowerMainWorkersOnlyWhileOverloaded());
    }

    @Test
    void mutatingUnloadedSpecThrowsIllegalStateExceptionNotNpe() {
        assertThrows(IllegalStateException.class, () -> DisconnectumConfig.applyPreset(ConfigPreset.BALANCED));
        assertThrows(IllegalStateException.class, () -> DisconnectumConfig.setChunkyMode(ChunkyMode.ASK));
    }
}
