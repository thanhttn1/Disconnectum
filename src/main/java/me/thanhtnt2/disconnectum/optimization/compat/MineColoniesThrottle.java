package me.thanhtnt2.disconnectum.optimization.compat;

import java.util.concurrent.atomic.LongAdder;
import java.util.function.BooleanSupplier;

import me.thanhtnt2.disconnectum.optimization.Disconnectum;
import me.thanhtnt2.disconnectum.optimization.api.BackgroundWorkThrottle;
import me.thanhtnt2.disconnectum.optimization.api.ServerLoadSnapshot;
import me.thanhtnt2.disconnectum.optimization.compat.MineColoniesBridge.MineColoniesBridgeException;
import me.thanhtnt2.disconnectum.optimization.config.DisconnectumConfig;
import net.minecraft.server.MinecraftServer;

public final class MineColoniesThrottle implements BackgroundWorkThrottle {

    public enum BridgeState { NOT_CHECKED, READY, NOT_INSTALLED, INCOMPATIBLE, DISABLED_AFTER_ERRORS }

    // floor > 0 because TickRateStateMachine.checkTransition divides tickRate by slownessFactor
    public static final double MIN_SLOWNESS_CAP = 0.25D;

    @FunctionalInterface
    interface BridgeFactory {
        SlownessControl create() throws ReflectiveOperationException;
    }

    private final BooleanSupplier modLoaded;
    private final BridgeFactory bridgeFactory;
    private final LongAdder clampCount = new LongAdder();

    private SlownessControl bridge;
    private volatile BridgeState bridgeState = BridgeState.NOT_CHECKED;
    private volatile double lastObservedFactor = 1.0D;
    private volatile double lastClampedFactor = 1.0D;
    private volatile boolean overloaded;

    public MineColoniesThrottle() {
        this(CompatRegistry::isMineColoniesLoaded,
                () -> MineColoniesBridge.create(MineColoniesThrottle.class.getClassLoader()));
    }

    MineColoniesThrottle(BooleanSupplier modLoaded, BridgeFactory bridgeFactory) {
        this.modLoaded = modLoaded;
        this.bridgeFactory = bridgeFactory;
    }

    public void probe() {
        resolveBridge();
    }

    public boolean onServerTickPreLowest(DisconnectumConfig.MineColonies config, boolean modEnabled, boolean serverOverloaded) {
        if (!modEnabled || !config.enabled()) {
            return false;
        }
        return onServerTickPreLowest(serverOverloaded, config.maxSlownessFactorWhileOverloaded());
    }

    // call from ServerTickEvent.Pre (LOWEST), after MineColonies' NORMAL listener writes slownessFactor
    public boolean onServerTickPreLowest(boolean serverOverloaded, double maxFactor) {
        if (!serverOverloaded) {
            return false;
        }
        SlownessControl control = resolveBridge();
        if (control == null) {
            return false;
        }
        double cap = Double.isFinite(maxFactor) ? Math.max(MIN_SLOWNESS_CAP, maxFactor) : 1.0D;
        try {
            double current = control.readSlownessFactor();
            lastObservedFactor = current;
            if (!Double.isFinite(current) || current > cap) {
                control.writeSlownessFactor(cap);
                lastClampedFactor = cap;
                clampCount.increment();
                return true;
            }
            return false;
        } catch (MineColoniesBridgeException exception) {
            bridge = null;
            bridgeState = BridgeState.DISABLED_AFTER_ERRORS;
            Disconnectum.LOGGER.error("MineColonies compat disabled after reflection failure", exception);
            return false;
        }
    }

    @Override
    public void onOverloadBegin(MinecraftServer server, ServerLoadSnapshot snapshot) {
        overloaded = true;
    }

    @Override
    public void onOverloadEnd(MinecraftServer server, ServerLoadSnapshot snapshot) {
        overloaded = false;
    }

    @Override
    public void onServerStopped() {
        overloaded = false;
        clampCount.reset();
        lastObservedFactor = 1.0D;
        lastClampedFactor = 1.0D;
        if (bridgeState == BridgeState.DISABLED_AFTER_ERRORS) {
            bridge = null;
            bridgeState = BridgeState.NOT_CHECKED;
        }
    }

    public BridgeState bridgeState() {
        return bridgeState;
    }

    public long clampCount() {
        return clampCount.sum();
    }

    public double lastObservedFactor() {
        return lastObservedFactor;
    }

    public double lastClampedFactor() {
        return lastClampedFactor;
    }

    public boolean isOverloaded() {
        return overloaded;
    }

    private SlownessControl resolveBridge() {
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
            Disconnectum.LOGGER.info("MineColonies {} detected, slownessFactor clamp ready",
                    CompatRegistry.modVersion(CompatRegistry.MINECOLONIES));
        } catch (ReflectiveOperationException | LinkageError exception) {
            bridgeState = BridgeState.INCOMPATIBLE;
            Disconnectum.LOGGER.warn("MineColonies {} detected but TickRateStateMachine.slownessFactor unavailable; compat disabled",
                    CompatRegistry.modVersion(CompatRegistry.MINECOLONIES), exception);
        }
        return bridge;
    }
}
