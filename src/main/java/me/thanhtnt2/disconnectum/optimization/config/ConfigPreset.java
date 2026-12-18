package me.thanhtnt2.disconnectum.optimization.config;

import java.util.Locale;
import java.util.Optional;

public enum ConfigPreset {

    RELAXED(new Values(
            true, 50.0D, 40.0D, 30.0D, 5.0D, 2500.0D, 0,
            ChunkyMode.ASK, 16,
            true, 4,
            true, 5000, 60, true,
            true, 30,
            true, true)),
    BALANCED(new Values(
            true, 45.0D, 35.0D, 15.0D, 3.0D, 1500.0D, 0,
            ChunkyMode.ASK, 8,
            true, 3,
            true, 3000, 60, true,
            true, 30,
            true, true)),
    STRICT(new Values(
            true, 40.0D, 30.0D, 10.0D, 2.0D, 1000.0D, 30,
            ChunkyMode.AUTO, 4,
            true, 2,
            true, 2000, 90, true,
            true, 60,
            true, true)),
    OFF(new Values(
            false, 45.0D, 35.0D, 15.0D, 3.0D, 1500.0D, 0,
            ChunkyMode.OFF, 0,
            false, 5,
            false, 3000, 60, false,
            false, 0,
            false, false));

    private final Values values;

    ConfigPreset(Values values) {
        this.values = values;
    }

    public Values settings() {
        return values;
    }

    public String commandName() {
        return name().toLowerCase(Locale.ROOT);
    }

    public static Optional<ConfigPreset> byName(String name) {
        for (ConfigPreset preset : values()) {
            if (preset.commandName().equalsIgnoreCase(name)) {
                return Optional.of(preset);
            }
        }
        return Optional.empty();
    }

    public record Values(
            boolean enabled,
            double enterTickMillis, double exitTickMillis,
            double enterLagMillis, double exitLagMillis,
            double spikeTickMillis, int startupGraceSeconds,
            ChunkyMode chunkyMode, int chunkyMaxWorkingCount,
            boolean threadsEnabled, int workerPriority,
            boolean forgiveServerStalls, int serverStallMillis, int maxStallGraceSeconds, boolean offTickHeartbeat,
            boolean watchdogEnabled, int watchdogGraceSeconds,
            boolean mineColoniesEnabled, boolean hiccupMeter) {
    }
}
