package me.thanhtnt2.disconnectum.optimization.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
    void onlyTheOffPresetDisablesTheMod() {
        for (ConfigPreset preset : ConfigPreset.values()) {
            assertEquals(preset != ConfigPreset.OFF, preset.settings().enabled());
        }
    }
}
