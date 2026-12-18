package me.thanhtnt2.disconnectum.optimization.throttle;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

import me.thanhtnt2.disconnectum.optimization.Disconnectum;
import me.thanhtnt2.disconnectum.optimization.api.BackgroundWorkThrottle;
import me.thanhtnt2.disconnectum.optimization.api.ServerLoadSnapshot;
import me.thanhtnt2.disconnectum.optimization.compat.CompatRegistry;
import me.thanhtnt2.disconnectum.optimization.config.ChunkyMode;
import me.thanhtnt2.disconnectum.optimization.config.DisconnectumConfig;
import me.thanhtnt2.disconnectum.optimization.monitor.ServerLoadMonitor;
import me.thanhtnt2.disconnectum.optimization.throttle.ChunkyBridge.ChunkyBridgeException;
import net.minecraft.server.MinecraftServer;

public final class ChunkyThrottle implements BackgroundWorkThrottle {

    public enum BridgeState { NOT_CHECKED, READY, NOT_INSTALLED, INCOMPATIBLE, DISABLED_AFTER_ERRORS }

    enum HoldState { AUTO_HELD, MANUAL_HELD, RESUME_REQUESTED }

    record ChunkyOptions(ChunkyMode mode, int warnAfterSeconds, int warnRepeatSeconds, int ignoreMinutes) {
    }

    @FunctionalInterface
    interface BridgeFactory {
        ChunkyControl create() throws ReflectiveOperationException;
    }

    private static final class HeldWorld {
        HoldState state;
        boolean windDownComplete;
        int postWindDownAttempts;

        HeldWorld(HoldState state) {
            this.state = state;
        }
    }

    static final int MAX_RESUME_ATTEMPTS = 15;
    private static final int MAX_BRIDGE_FAILURES = 3;

    static final long[] RESUME_COOLDOWN_NANOS = {
            8_000_000_000L,
            15_000_000_000L,
            30_000_000_000L
    };
    static final long RAPID_REOVERLOAD_WINDOW_NANOS = 30_000_000_000L;
    static final long STABLE_DECAY_NANOS = 60_000_000_000L;

    private final BooleanSupplier modLoaded;
    private final BridgeFactory bridgeFactory;
    private final Supplier<ChunkyOptions> optionsSupplier;
    private final LongSupplier clockNanos;
    private final BooleanSupplier serverStalledSupplier;

    private final Map<String, HeldWorld> heldWorlds = new ConcurrentHashMap<>();
    private ChunkyControl bridge;
    private volatile BridgeState bridgeState = BridgeState.NOT_CHECKED;
    private int consecutiveFailures;

    private boolean muted;
    private long mutedUntilNanos;
    private boolean warned;
    private long nextWarningNanos;

    private int backoffStep;
    private long lastAutoResumeNanos;
    private boolean awaitingStabilityCheck;
    private long resumeNotBeforeNanos;

    public ChunkyThrottle() {
        this(CompatRegistry::isChunkyLoaded,
                () -> ChunkyBridge.create(ChunkyThrottle.class.getClassLoader()),
                ChunkyThrottle::readConfigOptions,
                System::nanoTime,
                ServerLoadMonitor.INSTANCE::isStalling);
    }

    public ChunkyThrottle(BooleanSupplier serverStalledSupplier) {
        this(CompatRegistry::isChunkyLoaded,
                () -> ChunkyBridge.create(ChunkyThrottle.class.getClassLoader()),
                ChunkyThrottle::readConfigOptions,
                System::nanoTime,
                serverStalledSupplier);
    }

    ChunkyThrottle(BooleanSupplier modLoaded, BridgeFactory bridgeFactory,
                   Supplier<ChunkyOptions> optionsSupplier, LongSupplier clockNanos,
                   BooleanSupplier serverStalledSupplier) {
        this.modLoaded = modLoaded;
        this.bridgeFactory = bridgeFactory;
        this.optionsSupplier = optionsSupplier;
        this.clockNanos = clockNanos;
        this.serverStalledSupplier = serverStalledSupplier;
    }

    @Override
    public void onOverloadBegin(MinecraftServer server, ServerLoadSnapshot snapshot) {
        handleOverloadBegin(snapshot);
    }

    void handleOverloadBegin(ServerLoadSnapshot snapshot) {
        long now = clockNanos.getAsLong();
        if (awaitingStabilityCheck && now - lastAutoResumeNanos < RAPID_REOVERLOAD_WINDOW_NANOS) {
            backoffStep = Math.min(RESUME_COOLDOWN_NANOS.length - 1, backoffStep + 1);
            awaitingStabilityCheck = false;
        }
        resumeNotBeforeNanos = 0L;

        if (optionsSupplier.get().mode() == ChunkyMode.AUTO && !isMuted()) {
            pauseRunningTasks(HoldState.AUTO_HELD);
        }
    }

    @Override
    public void onOverloadEnd(MinecraftServer server, ServerLoadSnapshot snapshot) {
        handleOverloadEnd(snapshot);
    }

    void handleOverloadEnd(ServerLoadSnapshot snapshot) {
        warned = false;
        long now = clockNanos.getAsLong();
        if (hasState(HoldState.AUTO_HELD)) {
            resumeNotBeforeNanos = now + RESUME_COOLDOWN_NANOS[backoffStep];
        }
    }

    @Override
    public void onPeriodicTick(MinecraftServer server, ServerLoadSnapshot snapshot) {
        handlePeriodicTick(snapshot, config -> ChunkyWarning.broadcast(server, snapshot, config.ignoreMinutes()));
    }

    void handlePeriodicTick(ServerLoadSnapshot snapshot) {
        handlePeriodicTick(snapshot, config -> {});
    }

    private void handlePeriodicTick(ServerLoadSnapshot snapshot, Consumer<ChunkyOptions> warnSink) {
        ChunkyOptions options = optionsSupplier.get();
        boolean stalled = serverStalledSupplier.getAsBoolean();

        if (options.mode() == ChunkyMode.OFF) {
            promoteAutoHeldToResume();
            drainResumeRequested(stalled);
            return;
        }

        if (hasState(HoldState.RESUME_REQUESTED)) {
            drainResumeRequested(stalled);
        }

        if (snapshot.overloaded()) {
            pollWindDown();
            if (options.mode() == ChunkyMode.AUTO) {
                if (!isMuted()) {
                    pauseRunningTasks(HoldState.AUTO_HELD);
                }
                return;
            }
            warnIfChunkyIsRunning(snapshot, options, warnSink);
            return;
        }

        pollWindDown();
        long now = clockNanos.getAsLong();
        if (hasState(HoldState.AUTO_HELD) && now - resumeNotBeforeNanos >= 0L) {
            resumeMatching(HoldState.AUTO_HELD, stalled, true);
        }
        if (!hasState(HoldState.AUTO_HELD) && lastAutoResumeNanos != 0L
                && now - lastAutoResumeNanos >= STABLE_DECAY_NANOS) {
            backoffStep = 0;
            awaitingStabilityCheck = false;
        }
    }

    // lets ServerLoadEvents finish wind-down-then-resume even after enabled=false
    public void tickPendingReleases() {
        if (!hasPendingReleases()) {
            return;
        }
        drainResumeRequested(serverStalledSupplier.getAsBoolean());
    }

    public boolean hasPendingReleases() {
        return hasState(HoldState.RESUME_REQUESTED);
    }

    @Override
    public void onServerStopped() {
        heldWorlds.clear();
        bridge = null;
        bridgeState = BridgeState.NOT_CHECKED;
        consecutiveFailures = 0;
        muted = false;
        mutedUntilNanos = 0L;
        warned = false;
        nextWarningNanos = 0L;
        backoffStep = 0;
        lastAutoResumeNanos = 0L;
        awaitingStabilityCheck = false;
        resumeNotBeforeNanos = 0L;
    }

    public int continueAndMute() {
        ChunkyOptions options = optionsSupplier.get();
        muted = true;
        mutedUntilNanos = clockNanos.getAsLong() + options.ignoreMinutes() * 60_000_000_000L;
        resumeNotBeforeNanos = 0L;
        for (HeldWorld entry : heldWorlds.values()) {
            entry.state = HoldState.RESUME_REQUESTED;
        }
        return drainResumeRequested(false);
    }

    public int stopRunningTasks() {
        muted = false;
        int paused = pauseRunningTasks(HoldState.MANUAL_HELD);
        // pin any already wound-down auto-held worlds so cooldown won't resume them
        for (HeldWorld entry : heldWorlds.values()) {
            if (entry.state == HoldState.AUTO_HELD || entry.state == HoldState.RESUME_REQUESTED) {
                entry.state = HoldState.MANUAL_HELD;
                paused++;
            }
        }
        return paused;
    }

    public void releaseAll() {
        muted = false;
        warned = false;
        resumeNotBeforeNanos = 0L;
        promoteAutoHeldToResume();
        drainResumeRequested(false);
    }

    public List<String> heldWorlds() {
        return List.copyOf(heldWorlds.keySet());
    }

    public int autoHeldCount() {
        return countState(HoldState.AUTO_HELD);
    }

    public int manualHeldCount() {
        return countState(HoldState.MANUAL_HELD);
    }

    public BridgeState bridgeState() {
        return bridgeState;
    }

    public boolean isMutedNow() {
        return isMuted();
    }

    public int backoffStep() {
        return backoffStep;
    }

    public long currentCooldownSeconds() {
        return RESUME_COOLDOWN_NANOS[backoffStep] / 1_000_000_000L;
    }

    public int runningTaskCount() {
        ChunkyControl chunky = bridge();
        if (chunky == null) {
            return -1;
        }
        try {
            int count = chunky.runningWorlds().size();
            consecutiveFailures = 0;
            return count;
        } catch (ChunkyBridgeException exception) {
            recordFailure(exception);
            return -1;
        }
    }

    private void promoteAutoHeldToResume() {
        for (HeldWorld entry : heldWorlds.values()) {
            if (entry.state == HoldState.AUTO_HELD) {
                entry.state = HoldState.RESUME_REQUESTED;
            }
        }
    }

    private boolean isMuted() {
        if (muted && clockNanos.getAsLong() - mutedUntilNanos >= 0L) {
            muted = false;
        }
        return muted;
    }

    private void warnIfChunkyIsRunning(ServerLoadSnapshot snapshot, ChunkyOptions config,
                                       Consumer<ChunkyOptions> warnSink) {
        long now = clockNanos.getAsLong();
        if (snapshot.overloadedForMillis() < config.warnAfterSeconds() * 1000L
                || isMuted()
                || (warned && now - nextWarningNanos < 0L)) {
            return;
        }
        if (runningTaskCount() <= 0) {
            return;
        }
        warned = true;
        nextWarningNanos = now + config.warnRepeatSeconds() * 1_000_000_000L;
        warnSink.accept(config);
    }

    private int pauseRunningTasks(HoldState targetState) {
        ChunkyControl chunky = bridge();
        if (chunky == null) {
            return 0;
        }
        int paused = 0;
        try {
            for (String world : chunky.runningWorlds()) {
                HeldWorld existing = heldWorlds.get(world);
                if (existing != null) {
                    if (existing.state == HoldState.AUTO_HELD && targetState == HoldState.MANUAL_HELD) {
                        existing.state = HoldState.MANUAL_HELD;
                        paused++;
                    } else if (existing.state == HoldState.RESUME_REQUESTED) {
                        if (existing.windDownComplete) {
                            if (chunky.pause(world)) {
                                existing.windDownComplete = false;
                                existing.postWindDownAttempts = 0;
                                existing.state = targetState;
                                paused++;
                            }
                        } else {
                            existing.state = targetState;
                            paused++;
                        }
                    }
                    continue;
                }
                if (chunky.pause(world)) {
                    paused++;
                    heldWorlds.put(world, new HeldWorld(targetState));
                    Disconnectum.LOGGER.info("Paused Chunky task for {} ({})",
                            world, targetState == HoldState.MANUAL_HELD ? "manual" : "overload");
                }
            }
            consecutiveFailures = 0;
        } catch (ChunkyBridgeException exception) {
            recordFailure(exception);
        }
        return paused;
    }

    private void pollWindDown() {
        if (heldWorlds.isEmpty()) {
            return;
        }
        ChunkyControl chunky = bridge();
        if (chunky == null) {
            return;
        }
        try {
            for (String world : new ArrayList<>(heldWorlds.keySet())) {
                HeldWorld entry = heldWorlds.get(world);
                if (entry == null) {
                    continue;
                }
                boolean running = chunky.isRunning(world);
                if (!running) {
                    entry.windDownComplete = true;
                    if (chunky.isSavedTaskCancelledOrMissing(world)) {
                        heldWorlds.remove(world);
                        Disconnectum.LOGGER.info("Chunky task for {} was cancelled or finished; stopped tracking", world);
                    }
                } else if (entry.windDownComplete) {
                    // task became active again after finishing wind-down -> player resumed manually
                    heldWorlds.remove(world);
                }
            }
            consecutiveFailures = 0;
        } catch (ChunkyBridgeException exception) {
            recordFailure(exception);
        }
    }

    private int drainResumeRequested(boolean serverStalled) {
        return resumeMatching(HoldState.RESUME_REQUESTED, serverStalled, false);
    }

    private int resumeMatching(HoldState matchingState, boolean serverStalled, boolean recordAutoTimestamp) {
        if (heldWorlds.isEmpty()) {
            return 0;
        }
        ChunkyControl chunky = bridge();
        if (chunky == null) {
            heldWorlds.clear();
            return 0;
        }
        int resumed = 0;
        try {
            for (String world : new ArrayList<>(heldWorlds.keySet())) {
                HeldWorld entry = heldWorlds.get(world);
                if (entry == null || entry.state != matchingState) {
                    continue;
                }
                if (resumeWorld(chunky, world, entry, serverStalled, recordAutoTimestamp)) {
                    resumed++;
                }
            }
            consecutiveFailures = 0;
        } catch (ChunkyBridgeException exception) {
            recordFailure(exception);
        }
        return resumed;
    }

    private boolean resumeWorld(ChunkyControl chunky, String world, HeldWorld entry,
                                boolean serverStalled, boolean recordAutoTimestamp) {
        if (serverStalled) {
            return false;
        }
        // GenerationTask.stopped isn't volatile and stays in generationTasks until in-flight chunks finish;
        // wait out wind-down without burning postWindDownAttempts
        if (chunky.isRunning(world)) {
            if (entry.windDownComplete) {
                heldWorlds.remove(world);
            }
            return false;
        }
        entry.windDownComplete = true;
        if (chunky.isSavedTaskCancelledOrMissing(world)) {
            heldWorlds.remove(world);
            Disconnectum.LOGGER.info("Chunky task for {} was cancelled or finished; stopped tracking", world);
            return false;
        }
        if (chunky.resume(world)) {
            heldWorlds.remove(world);
            if (recordAutoTimestamp) {
                lastAutoResumeNanos = clockNanos.getAsLong();
                awaitingStabilityCheck = true;
            }
            Disconnectum.LOGGER.info("Continued Chunky task for {}", world);
            return true;
        }
        entry.postWindDownAttempts++;
        if (entry.postWindDownAttempts >= MAX_RESUME_ATTEMPTS) {
            heldWorlds.remove(world);
            Disconnectum.LOGGER.warn("Gave up continuing Chunky task for {}; use /chunky continue", world);
        }
        return false;
    }

    private boolean hasState(HoldState target) {
        for (HeldWorld entry : heldWorlds.values()) {
            if (entry.state == target) {
                return true;
            }
        }
        return false;
    }

    private int countState(HoldState target) {
        int count = 0;
        for (HeldWorld entry : heldWorlds.values()) {
            if (entry.state == target) {
                count++;
            }
        }
        return count;
    }

    private void recordFailure(ChunkyBridgeException exception) {
        consecutiveFailures++;
        if (consecutiveFailures == 1) {
            Disconnectum.LOGGER.warn("Talking to Chunky failed (Chunky {}); will retry",
                    CompatRegistry.modVersion(CompatRegistry.CHUNKY), exception);
        }
        if (consecutiveFailures >= MAX_BRIDGE_FAILURES) {
            bridge = null;
            bridgeState = BridgeState.DISABLED_AFTER_ERRORS;
            heldWorlds.clear();
            Disconnectum.LOGGER.error("Chunky integration disabled for this session after {} failures in a row."
                    + " Use /chunky commands manually.", consecutiveFailures);
        }
    }

    private ChunkyControl bridge() {
        if (bridge != null) {
            return bridge;
        }
        if (bridgeState != BridgeState.NOT_CHECKED) {
            return null;
        }
        if (!modLoaded.getAsBoolean()) {
            bridgeState = BridgeState.NOT_INSTALLED;
            return null;
        }
        try {
            bridge = bridgeFactory.create();
            bridgeState = BridgeState.READY;
            Disconnectum.LOGGER.info("Chunky {} detected, integration ready",
                    CompatRegistry.modVersion(CompatRegistry.CHUNKY));
        } catch (ReflectiveOperationException | LinkageError exception) {
            bridgeState = BridgeState.INCOMPATIBLE;
            Disconnectum.LOGGER.warn("Chunky {} is installed but its API changed; integration disabled",
                    CompatRegistry.modVersion(CompatRegistry.CHUNKY), exception);
        }
        return bridge;
    }

    private static ChunkyOptions readConfigOptions() {
        DisconnectumConfig.Chunky cfg = DisconnectumConfig.get().chunky();
        return new ChunkyOptions(cfg.mode(), cfg.warnAfterSeconds(), cfg.warnRepeatSeconds(), cfg.ignoreMinutes());
    }
}
