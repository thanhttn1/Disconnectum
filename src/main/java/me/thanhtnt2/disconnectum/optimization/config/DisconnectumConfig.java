package me.thanhtnt2.disconnectum.optimization.config;

import java.util.List;

import net.neoforged.fml.event.config.ModConfigEvent;
import net.neoforged.neoforge.common.ModConfigSpec;

public final class DisconnectumConfig {

    private static final ModConfigSpec.Builder BUILDER = new ModConfigSpec.Builder();

    private static final ModConfigSpec.BooleanValue ENABLED = BUILDER
            .comment("Master switch. When false, Disconnectum restores threads, releases held work, and stays idle.")
            .define("enabled", true);
    private static final ModConfigSpec.BooleanValue LOG_TRANSITIONS = BUILDER
            .comment("Log one line each time the server enters or leaves overload.")
            .define("logTransitions", true);

    private static final ModConfigSpec.DoubleValue ENTER_TICK_MILLIS;
    private static final ModConfigSpec.DoubleValue EXIT_TICK_MILLIS;
    private static final ModConfigSpec.DoubleValue ENTER_LAG_MILLIS;
    private static final ModConfigSpec.DoubleValue EXIT_LAG_MILLIS;
    private static final ModConfigSpec.DoubleValue SMOOTHING_FACTOR;
    private static final ModConfigSpec.DoubleValue SPIKE_TICK_MILLIS;
    private static final ModConfigSpec.IntValue RECOVERY_TICKS;
    private static final ModConfigSpec.IntValue MIN_THROTTLE_MILLIS;
    private static final ModConfigSpec.IntValue LAG_SAMPLE_CAP_MILLIS;
    private static final ModConfigSpec.IntValue STARTUP_GRACE_SECONDS;

    private static final ModConfigSpec.EnumValue<ChunkyMode> CHUNKY_MODE;
    private static final ModConfigSpec.IntValue CHUNKY_WARN_AFTER_SECONDS;
    private static final ModConfigSpec.IntValue CHUNKY_WARN_REPEAT_SECONDS;
    private static final ModConfigSpec.IntValue CHUNKY_IGNORE_MINUTES;
    private static final ModConfigSpec.IntValue CHUNKY_MAX_WORKING_COUNT;

    private static final ModConfigSpec.BooleanValue THREADS_ENABLED;
    private static final ModConfigSpec.IntValue THREADS_PRIORITY;
    private static final ModConfigSpec.IntValue THREADS_SCAN_INTERVAL_TICKS;
    private static final ModConfigSpec.ConfigValue<List<? extends String>> THREADS_NAME_PREFIXES;
    private static final ModConfigSpec.BooleanValue THREADS_LOWER_MAIN_ONLY_WHILE_OVERLOADED;
    private static final ModConfigSpec.BooleanValue THREADS_OVERRIDE_THREAD_MODS;

    private static final ModConfigSpec.BooleanValue KEEP_ALIVE_FORGIVE_STALLS;
    private static final ModConfigSpec.IntValue KEEP_ALIVE_STALL_MILLIS;
    private static final ModConfigSpec.IntValue KEEP_ALIVE_MAX_STALL_GRACE_SECONDS;
    private static final ModConfigSpec.BooleanValue KEEP_ALIVE_OFF_TICK_HEARTBEAT;
    private static final ModConfigSpec.IntValue KEEP_ALIVE_HEARTBEAT_TRIGGER_MILLIS;
    private static final ModConfigSpec.IntValue KEEP_ALIVE_HEARTBEAT_INTERVAL_MILLIS;
    private static final ModConfigSpec.IntValue KEEP_ALIVE_SERVER_READ_TIMEOUT_SECONDS;
    private static final ModConfigSpec.IntValue KEEP_ALIVE_LOGIN_TIMEOUT_SECONDS;

    private static final ModConfigSpec.BooleanValue WATCHDOG_ENABLED;
    private static final ModConfigSpec.IntValue WATCHDOG_GRACE_SECONDS;
    private static final ModConfigSpec.BooleanValue WATCHDOG_DEFER_TO_TT20;

    private static final ModConfigSpec.BooleanValue MINECOLONIES_ENABLED;
    private static final ModConfigSpec.DoubleValue MINECOLONIES_MAX_SLOWNESS_FACTOR;

    private static final ModConfigSpec.BooleanValue DIAG_HICCUP_METER;
    private static final ModConfigSpec.IntValue DIAG_HICCUP_THRESHOLD;
    private static final ModConfigSpec.IntValue DIAG_STALL_SENSOR_INTERVAL;

    static {
        BUILDER.comment("Server overload detection and hysteresis thresholds.")
                .push("monitor");
        ENTER_TICK_MILLIS = BUILDER
                .comment("Smoothed tick duration (ms) at or above which the server counts as overloaded.")
                .defineInRange("enterTickMillis", 45.0D, 5.0D, 5000.0D);
        EXIT_TICK_MILLIS = BUILDER
                .comment("Smoothed tick duration (ms) required to leave overload.")
                .defineInRange("exitTickMillis", 35.0D, 1.0D, 5000.0D);
        ENTER_LAG_MILLIS = BUILDER
                .comment("Smoothed loop lag (ms behind schedule) at or above which the server counts as overloaded.")
                .defineInRange("enterLagMillis", 15.0D, 1.0D, 5000.0D);
        EXIT_LAG_MILLIS = BUILDER
                .comment("Smoothed loop lag (ms) required to leave overload.")
                .defineInRange("exitLagMillis", 3.0D, 0.0D, 5000.0D);
        SMOOTHING_FACTOR = BUILDER
                .comment("EMA weight of the newest tick sample (lower = calmer, higher = faster reaction).")
                .defineInRange("smoothingFactor", 0.1D, 0.01D, 1.0D);
        SPIKE_TICK_MILLIS = BUILDER
                .comment("Single tick or unpaused inter-tick stall at least this long (ms) triggers overload immediately.")
                .defineInRange("spikeTickMillis", 1500.0D, 100.0D, 60000.0D);
        RECOVERY_TICKS = BUILDER
                .comment("Consecutive calm ticks required before leaving overload (20 ticks = 1 s).")
                .defineInRange("recoveryTicks", 40, 1, 2400);
        MIN_THROTTLE_MILLIS = BUILDER
                .comment("Minimum duration (ms) overload state stays active to prevent flapping.")
                .defineInRange("minThrottleMillis", 3000, 0, 600000);
        LAG_SAMPLE_CAP_MILLIS = BUILDER
                .comment("Upper cap (ms) on each unpaused loop-lag sample so huge stalls still register without overflowing the average.")
                .defineInRange("lagSampleCapMillis", 2000, 100, 60000);
        STARTUP_GRACE_SECONDS = BUILDER
                .comment("Treat the server as overloaded for this many seconds after start (useful with chunky.mode = AUTO). 0 disables.")
                .defineInRange("startupGraceSeconds", 0, 0, 600);
        BUILDER.pop();

        BUILDER.comment("Optional Chunky pre-generator integration (reflection only, no hard dependency).")
                .push("chunky");
        CHUNKY_MODE = BUILDER
                .comment("ASK  = warn with clickable buttons when overloaded while Chunky runs.",
                        "AUTO = pause Chunky automatically while overloaded and resume with backoff afterwards.",
                        "OFF  = leave Chunky tasks alone.")
                .defineEnum("mode", ChunkyMode.ASK);
        CHUNKY_WARN_AFTER_SECONDS = BUILDER
                .comment("ASK mode: seconds of continuous overload before showing the warning.")
                .defineInRange("warnAfterSeconds", 10, 0, 600);
        CHUNKY_WARN_REPEAT_SECONDS = BUILDER
                .comment("ASK mode: minimum seconds between repeated warnings.")
                .defineInRange("warnRepeatSeconds", 90, 10, 3600);
        CHUNKY_IGNORE_MINUTES = BUILDER
                .comment("Minutes to mute warnings or auto-pausing after choosing 'Continue Chunky'.")
                .defineInRange("ignoreMinutes", 10, 1, 240);
        CHUNKY_MAX_WORKING_COUNT = BUILDER
                .comment("Max simultaneous chunk requests Chunky keeps in flight (Chunky default: 50; 0 = untouched).",
                        "Applied via chunky.maxWorkingCount unless already set in JVM args. Requires game restart.")
                .gameRestart()
                .defineInRange("maxWorkingCount", 8, 0, 512);
        BUILDER.pop();

        BUILDER.comment("Background worker thread priority governance.")
                .push("threads");
        THREADS_ENABLED = BUILDER
                .comment("Enable worker thread priority lowering.")
                .define("lowerWorkerPriority", true);
        THREADS_PRIORITY = BUILDER
                .comment("Java thread priority for matching threads (1 lowest, 5 normal; clamped strictly below server thread priority).")
                .defineInRange("workerPriority", 3, 1, 5);
        THREADS_SCAN_INTERVAL_TICKS = BUILDER
                .comment("Ticks between thread-pool sweeps.")
                .defineInRange("scanIntervalTicks", 100, 20, 2400);
        THREADS_NAME_PREFIXES = BUILDER
                .comment("Thread name prefixes lowered while enabled. Defaults to Chunky- only so vanilla Worker-Main- chunk/light threads are not starved.")
                .defineListAllowEmpty("threadNamePrefixes", List.of("Chunky-"), () -> "Chunky-",
                        value -> value instanceof String text && !text.isBlank());
        THREADS_LOWER_MAIN_ONLY_WHILE_OVERLOADED = BUILDER
                .comment("Opt-in: also lower vanilla Worker-Main- threads strictly while the server is overloaded (restored on recovery).")
                .define("lowerMainWorkersOnlyWhileOverloaded", false);
        THREADS_OVERRIDE_THREAD_MODS = BUILDER
                .comment("If false, Disconnectum defers Worker-Main- priority management when ThreadTweak is installed.")
                .define("overrideThreadMods", false);
        BUILDER.pop();

        BUILDER.comment("Keep-alive, stall heartbeat, and login/read timeout protection.")
                .push("keepAlive");
        KEEP_ALIVE_FORGIVE_STALLS = BUILDER
                .comment("Postpone server keep-alive timeouts caused by tick, autosave, inter-tick, or whole-JVM stalls up to maxStallGraceSeconds.")
                .define("forgiveServerStalls", true);
        KEEP_ALIVE_STALL_MILLIS = BUILDER
                .comment("Minimum stall duration (ms) before keep-alive forgiveness applies.")
                .defineInRange("serverStallMillis", 3000, 500, 14000);
        KEEP_ALIVE_MAX_STALL_GRACE_SECONDS = BUILDER
                .comment("Hard upper bound (seconds) on stall keep-alive forgiveness and off-tick heartbeats so dead clients still disconnect.")
                .defineInRange("maxStallGraceSeconds", 60, 15, 300);
        KEEP_ALIVE_OFF_TICK_HEARTBEAT = BUILDER
                .comment("Send lightweight off-tick heartbeats during long server stalls so even unmodded clients do not hit their 30 s read timeout.")
                .define("offTickHeartbeat", true);
        KEEP_ALIVE_HEARTBEAT_TRIGGER_MILLIS = BUILDER
                .comment("Stall duration (ms) before off-tick heartbeats start firing.")
                .defineInRange("heartbeatTriggerMillis", 8000, 2000, 25000);
        KEEP_ALIVE_HEARTBEAT_INTERVAL_MILLIS = BUILDER
                .comment("Interval (ms) between off-tick heartbeats during an active stall.")
                .defineInRange("heartbeatIntervalMillis", 10000, 2000, 20000);
        KEEP_ALIVE_SERVER_READ_TIMEOUT_SECONDS = BUILDER
                .comment("Server TCP Netty read timeout in seconds (vanilla: 30; 0 = untouched). Never lowers a higher timeout set by another mod.")
                .defineInRange("serverReadTimeoutSeconds", 90, 0, 600);
        KEEP_ALIVE_LOGIN_TIMEOUT_SECONDS = BUILDER
                .comment("Server login phase timeout in seconds (vanilla: 30 s / 600 ticks). Never lowers a higher timeout.")
                .defineInRange("loginTimeoutSeconds", 90, 30, 600);
        BUILDER.pop();

        BUILDER.comment("Bounded, deadlock-safe ServerWatchdog grace on dedicated servers.")
                .push("watchdog");
        WATCHDOG_ENABLED = BUILDER
                .comment("Allow bounded watchdog grace when the server thread is stalled but still making progress and not deadlocked.")
                .define("enabled", true);
        WATCHDOG_GRACE_SECONDS = BUILDER
                .comment("Maximum extra seconds beyond server.properties max-tick-time (default 60 s + 30 s = 90 s hard cap). 0 disables.")
                .defineInRange("graceSeconds", 30, 0, 180);
        WATCHDOG_DEFER_TO_TT20 = BUILDER
                .comment("Defer watchdog handling when TT20 is installed.")
                .define("deferToTt20", true);
        BUILDER.pop();

        BUILDER.comment("Optional MineColonies tick-rate safeguard (reflection only, no hard dependency).")
                .push("mineColonies");
        MINECOLONIES_ENABLED = BUILDER
                .comment("Clamp MineColonies TickRateStateMachine.slownessFactor while overloaded to prevent its lag catch-up spiral.")
                .define("enabled", true);
        MINECOLONIES_MAX_SLOWNESS_FACTOR = BUILDER
                .comment("Upper clamp for TickRateStateMachine.slownessFactor while overloaded (1.0 disables 5x acceleration under lag).")
                .defineInRange("maxSlownessFactorWhileOverloaded", 1.0D, 0.25D, 5.0D);
        BUILDER.pop();

        BUILDER.comment("Whole-JVM freeze meter and stall sensor.")
                .push("diagnostics");
        DIAG_HICCUP_METER = BUILDER
                .comment("Detect whole-JVM freezes (STW GC, OS swap, CPU starvation) and feed them into keep-alive diagnostics.")
                .define("hiccupMeter", true);
        DIAG_HICCUP_THRESHOLD = BUILDER
                .comment("Minimum freeze duration (ms) counted and logged by the hiccup meter.")
                .defineInRange("hiccupThresholdMillis", 1000, 100, 60000);
        DIAG_STALL_SENSOR_INTERVAL = BUILDER
                .comment("Polling interval (ms) for the off-tick stall sensor.")
                .defineInRange("stallSensorIntervalMillis", 250, 50, 2000);
        BUILDER.pop();
    }

    public static final ModConfigSpec SPEC = BUILDER.build();

    // .gameRestart() keeps ConfigValue.get() cached at startup value; use getRaw() for live pending TOML value
    private static volatile int effectiveChunkyCap = -1;
    private static volatile Snapshot current = buildSnapshot();

    private DisconnectumConfig() {
    }

    public static Snapshot get() {
        return current;
    }

    public static void onConfigLoad(ModConfigEvent.Loading event) {
        if (event.getConfig().getSpec() != SPEC) {
            return;
        }
        current = buildSnapshot();
    }

    public static void onConfigReload(ModConfigEvent.Reloading event) {
        if (event.getConfig().getSpec() != SPEC) {
            return;
        }
        current = buildSnapshot();
    }

    public static void markChunkyCapApplied(int appliedCap) {
        effectiveChunkyCap = appliedCap;
        current = buildSnapshot();
    }

    public static int effectiveChunkyCap() {
        return effectiveChunkyCap;
    }

    public static boolean isChunkyRestartRequired() {
        int applied = effectiveChunkyCap;
        if (applied < 0) {
            return false;
        }
        return current.chunky().pendingMaxWorkingCount() != applied;
    }

    public static void applyPreset(ConfigPreset preset) {
        requireLoaded();
        ConfigPreset.Values values = preset.settings();
        ENABLED.set(values.enabled());
        ENTER_TICK_MILLIS.set(values.enterTickMillis());
        EXIT_TICK_MILLIS.set(values.exitTickMillis());
        ENTER_LAG_MILLIS.set(values.enterLagMillis());
        EXIT_LAG_MILLIS.set(values.exitLagMillis());
        SPIKE_TICK_MILLIS.set(values.spikeTickMillis());
        STARTUP_GRACE_SECONDS.set(values.startupGraceSeconds());
        CHUNKY_MODE.set(values.chunkyMode());
        CHUNKY_MAX_WORKING_COUNT.set(values.chunkyMaxWorkingCount());
        THREADS_ENABLED.set(values.threadsEnabled());
        THREADS_PRIORITY.set(values.workerPriority());
        KEEP_ALIVE_FORGIVE_STALLS.set(values.forgiveServerStalls());
        KEEP_ALIVE_STALL_MILLIS.set(values.serverStallMillis());
        KEEP_ALIVE_MAX_STALL_GRACE_SECONDS.set(values.maxStallGraceSeconds());
        KEEP_ALIVE_OFF_TICK_HEARTBEAT.set(values.offTickHeartbeat());
        WATCHDOG_ENABLED.set(values.watchdogEnabled());
        WATCHDOG_GRACE_SECONDS.set(values.watchdogGraceSeconds());
        MINECOLONIES_ENABLED.set(values.mineColoniesEnabled());
        DIAG_HICCUP_METER.set(values.hiccupMeter());
        SPEC.save();
        current = buildSnapshot();
    }

    public static void setChunkyMode(ChunkyMode mode) {
        requireLoaded();
        CHUNKY_MODE.set(mode);
        SPEC.save();
        current = buildSnapshot();
    }

    private static void requireLoaded() {
        // ModConfigSpec.ConfigValue#set throws NPE before load; translate to ISE for callers
        if (!SPEC.isLoaded()) {
            throw new IllegalStateException("Disconnectum config is not loaded yet");
        }
    }

    private static Snapshot buildSnapshot() {
        Monitor monitor = new Monitor(
                read(ENTER_TICK_MILLIS), read(EXIT_TICK_MILLIS),
                read(ENTER_LAG_MILLIS), read(EXIT_LAG_MILLIS),
                read(SMOOTHING_FACTOR), read(SPIKE_TICK_MILLIS),
                read(RECOVERY_TICKS), read(MIN_THROTTLE_MILLIS),
                read(LAG_SAMPLE_CAP_MILLIS), read(STARTUP_GRACE_SECONDS));
        int specChunkyCap = read(CHUNKY_MAX_WORKING_COUNT);
        int pending = SPEC.isLoaded() ? CHUNKY_MAX_WORKING_COUNT.getRaw() : CHUNKY_MAX_WORKING_COUNT.getDefault();
        int effective = effectiveChunkyCap >= 0 ? effectiveChunkyCap : specChunkyCap;
        Chunky chunky = new Chunky(
                read(CHUNKY_MODE), read(CHUNKY_WARN_AFTER_SECONDS),
                read(CHUNKY_WARN_REPEAT_SECONDS), read(CHUNKY_IGNORE_MINUTES),
                effective, pending);
        Threads threads = new Threads(
                read(THREADS_ENABLED), read(THREADS_PRIORITY), read(THREADS_SCAN_INTERVAL_TICKS),
                List.copyOf(read(THREADS_NAME_PREFIXES)),
                read(THREADS_LOWER_MAIN_ONLY_WHILE_OVERLOADED),
                read(THREADS_OVERRIDE_THREAD_MODS));
        KeepAlive keepAlive = new KeepAlive(
                read(KEEP_ALIVE_FORGIVE_STALLS),
                read(KEEP_ALIVE_STALL_MILLIS),
                read(KEEP_ALIVE_MAX_STALL_GRACE_SECONDS),
                read(KEEP_ALIVE_OFF_TICK_HEARTBEAT),
                read(KEEP_ALIVE_HEARTBEAT_TRIGGER_MILLIS),
                read(KEEP_ALIVE_HEARTBEAT_INTERVAL_MILLIS),
                read(KEEP_ALIVE_SERVER_READ_TIMEOUT_SECONDS),
                read(KEEP_ALIVE_LOGIN_TIMEOUT_SECONDS));
        Watchdog watchdog = new Watchdog(
                read(WATCHDOG_ENABLED), read(WATCHDOG_GRACE_SECONDS), read(WATCHDOG_DEFER_TO_TT20));
        MineColonies mineColonies = new MineColonies(
                read(MINECOLONIES_ENABLED), read(MINECOLONIES_MAX_SLOWNESS_FACTOR));
        Diagnostics diagnostics = new Diagnostics(
                read(DIAG_HICCUP_METER), read(DIAG_HICCUP_THRESHOLD), read(DIAG_STALL_SENSOR_INTERVAL));
        return new Snapshot(read(ENABLED), read(LOG_TRANSITIONS),
                monitor, chunky, threads, keepAlive, watchdog, mineColonies, diagnostics);
    }

    private static <T> T read(ModConfigSpec.ConfigValue<T> value) {
        return SPEC.isLoaded() ? value.get() : value.getDefault();
    }

    public record Snapshot(
            boolean enabled, boolean logTransitions,
            Monitor monitor, Chunky chunky, Threads threads, KeepAlive keepAlive,
            Watchdog watchdog, MineColonies mineColonies, Diagnostics diagnostics) {
    }

    public record Monitor(
            double enterTickMillis, double exitTickMillis,
            double enterLagMillis, double exitLagMillis,
            double smoothingFactor, double spikeTickMillis,
            int recoveryTicks, int minThrottleMillis,
            int lagSampleCapMillis, int startupGraceSeconds) {
    }

    public record Chunky(
            ChunkyMode mode, int warnAfterSeconds, int warnRepeatSeconds,
            int ignoreMinutes, int maxWorkingCount, int pendingMaxWorkingCount) {
    }

    public record Threads(
            boolean enabled, int workerPriority, int scanIntervalTicks,
            List<String> namePrefixes, boolean lowerMainWorkersOnlyWhileOverloaded,
            boolean overrideThreadMods) {
    }

    public record KeepAlive(
            boolean forgiveServerStalls, int serverStallMillis, int maxStallGraceSeconds,
            boolean offTickHeartbeat, int heartbeatTriggerMillis, int heartbeatIntervalMillis,
            int serverReadTimeoutSeconds, int loginTimeoutSeconds) {
    }

    public record Watchdog(boolean enabled, int graceSeconds, boolean deferToTt20) {
    }

    public record MineColonies(boolean enabled, double maxSlownessFactorWhileOverloaded) {
    }

    public record Diagnostics(boolean hiccupMeter, int hiccupThresholdMillis, int stallSensorIntervalMillis) {
    }
}
