package me.thanhtnt2.disconnectum.optimization.monitor;

import me.thanhtnt2.disconnectum.optimization.Disconnectum;
import me.thanhtnt2.disconnectum.optimization.api.BackgroundWorkThrottle;
import me.thanhtnt2.disconnectum.optimization.api.DisconnectumApi;
import me.thanhtnt2.disconnectum.optimization.api.ServerLoadSnapshot;
import me.thanhtnt2.disconnectum.optimization.api.event.OverloadStateChangedEvent;
import me.thanhtnt2.disconnectum.optimization.compat.MineColoniesThrottle;
import me.thanhtnt2.disconnectum.optimization.config.DisconnectumConfig;
import me.thanhtnt2.disconnectum.optimization.monitor.ServerLoadMonitor.Transition;
import me.thanhtnt2.disconnectum.optimization.network.KeepAliveStats;
import me.thanhtnt2.disconnectum.optimization.network.StallHeartbeatService;
import me.thanhtnt2.disconnectum.optimization.throttle.ChunkyThrottle;
import me.thanhtnt2.disconnectum.optimization.throttle.WorkerThreadGovernor;
import net.minecraft.server.MinecraftServer;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.server.ServerStartingEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

public final class ServerLoadEvents {

    private static final int PERIODIC_INTERVAL_TICKS = 20;

    private final ServerLoadMonitor monitor = ServerLoadMonitor.INSTANCE;
    private final ChunkyThrottle chunkyThrottle;
    private final MineColoniesThrottle mineColoniesThrottle;
    private final WorkerThreadGovernor governor;
    private final HiccupMeter hiccupMeter;
    private final StallSensor stallSensor;

    private long tickCounter;
    private boolean startupGraceStarted;
    private boolean active;
    private boolean wasOverloaded;

    public ServerLoadEvents(ChunkyThrottle chunkyThrottle,
                            MineColoniesThrottle mineColoniesThrottle,
                            WorkerThreadGovernor governor,
                            HiccupMeter hiccupMeter,
                            StallSensor stallSensor) {
        this.chunkyThrottle = chunkyThrottle;
        this.mineColoniesThrottle = mineColoniesThrottle;
        this.governor = governor;
        this.hiccupMeter = hiccupMeter;
        this.stallSensor = stallSensor;
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public void onTickStart(ServerTickEvent.Pre event) {
        DisconnectumConfig.Snapshot settings = DisconnectumConfig.get();
        if (!settings.enabled()) {
            return;
        }
        long nowNanos = System.nanoTime();
        stallSensor.markProgress(nowNanos);
        MinecraftServer server = event.getServer();
        boolean pausedGap = stallSensor.consumePausedSinceLastTick() || server.isPaused();
        long targetTickNanos = server.tickRateManager().nanosecondsPerTick();
        boolean sprinting = server.tickRateManager().isSprinting();
        monitor.onTickStart(nowNanos, settings.monitor(), targetTickNanos, pausedGap, sprinting);
    }

    // runs after MineColonies' NORMAL pre-tick listener so slownessFactor clamp applies before entities tick
    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void onTickStartLowest(ServerTickEvent.Pre event) {
        DisconnectumConfig.Snapshot settings = DisconnectumConfig.get();
        mineColoniesThrottle.onServerTickPreLowest(
                settings.mineColonies(), settings.enabled(), monitor.snapshot().overloaded());
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void onTickEnd(ServerTickEvent.Post event) {
        DisconnectumConfig.Snapshot settings = DisconnectumConfig.get();
        MinecraftServer server = event.getServer();
        if (!settings.enabled()) {
            deactivate(server);
            tickCounter++;
            if (tickCounter % PERIODIC_INTERVAL_TICKS == 0 && chunkyThrottle.hasPendingReleases()) {
                chunkyThrottle.tickPendingReleases();
            }
            return;
        }
        active = true;
        syncBackgroundMonitors(server, settings);

        long nowNanos = System.nanoTime();
        stallSensor.markProgress(nowNanos);
        Transition transition = monitor.onTickEnd(nowNanos, settings.monitor());
        if (transition != Transition.NONE) {
            dispatch(server, transition, settings);
        }

        boolean overloaded = monitor.snapshot().overloaded();
        tickCounter++;
        if (tickCounter % settings.threads().scanIntervalTicks() == 0) {
            governor.sweep(settings.threads(), true, overloaded);
        }
        if (tickCounter % PERIODIC_INTERVAL_TICKS == 0) {
            runPeriodicHooks(server);
        }
    }

    // LOWEST runs after Chunky's NORMAL ServerStarting listener so auto-resumed tasks are already visible
    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void onServerStarting(ServerStartingEvent event) {
        MinecraftServer server = event.getServer();
        DisconnectumConfig.Snapshot settings = DisconnectumConfig.get();
        monitor.markServerStarted(System.nanoTime());
        if (settings.enabled()) {
            stallSensor.start(server);
            if (settings.diagnostics().hiccupMeter()) {
                hiccupMeter.start();
            }
        }
        beginStartupGrace(server);
    }

    @SubscribeEvent
    public void onServerStarted(ServerStartedEvent event) {
        MinecraftServer server = event.getServer();
        beginStartupGrace(server);
        mineColoniesThrottle.probe();
        DisconnectumConfig.Snapshot settings = DisconnectumConfig.get();
        governor.sweep(settings.threads(), settings.enabled(), monitor.snapshot().overloaded());
    }

    @SubscribeEvent
    public void onServerStopped(ServerStoppedEvent event) {
        stallSensor.stop();
        stallSensor.reset();
        hiccupMeter.stop();
        hiccupMeter.reset();
        governor.restoreAll();
        StallHeartbeatService.clearAll();
        KeepAliveStats.reset();
        WatchdogGuard.reset();

        active = false;
        wasOverloaded = false;
        startupGraceStarted = false;
        tickCounter = 0L;
        monitor.reset();

        for (BackgroundWorkThrottle throttle : DisconnectumApi.getThrottles()) {
            try {
                throttle.onServerStopped();
            } catch (RuntimeException | LinkageError exception) {
                Disconnectum.LOGGER.error("Throttle {} failed while the server stopped", throttle, exception);
            }
        }
    }

    private void syncBackgroundMonitors(MinecraftServer server, DisconnectumConfig.Snapshot settings) {
        if (!stallSensor.isRunning()) {
            stallSensor.start(server);
        }
        boolean wantHiccup = settings.diagnostics().hiccupMeter();
        if (wantHiccup && !hiccupMeter.isRunning()) {
            hiccupMeter.start();
        } else if (!wantHiccup && hiccupMeter.isRunning()) {
            hiccupMeter.stop();
        }
    }

    private void deactivate(MinecraftServer server) {
        if (!active) {
            return;
        }
        active = false;
        boolean previouslyOverloaded = wasOverloaded || monitor.snapshot().overloaded();
        wasOverloaded = false;

        monitor.reset();
        governor.restoreAll();
        hiccupMeter.stop();
        stallSensor.stop();
        chunkyThrottle.releaseAll();

        if (previouslyOverloaded) {
            for (BackgroundWorkThrottle throttle : DisconnectumApi.getThrottles()) {
                if (throttle == chunkyThrottle) {
                    continue;
                }
                try {
                    throttle.onOverloadEnd(server, ServerLoadSnapshot.IDLE);
                } catch (RuntimeException | LinkageError exception) {
                    Disconnectum.LOGGER.error("Throttle {} failed while the mod was switched off", throttle, exception);
                }
            }
            NeoForge.EVENT_BUS.post(new OverloadStateChangedEvent(server, ServerLoadSnapshot.IDLE, false));
        }
        Disconnectum.LOGGER.info("Disconnectum switched off: held tasks released, thread priorities restored");
    }

    private void beginStartupGrace(MinecraftServer server) {
        DisconnectumConfig.Snapshot settings = DisconnectumConfig.get();
        int graceSeconds = settings.monitor().startupGraceSeconds();
        if (!settings.enabled() || graceSeconds <= 0 || startupGraceStarted) {
            return;
        }
        startupGraceStarted = true;
        Transition transition = monitor.beginStartupGrace(System.nanoTime(), graceSeconds * 1000L);
        if (transition != Transition.NONE) {
            dispatch(server, transition, settings);
        }
    }

    private void dispatch(MinecraftServer server, Transition transition, DisconnectumConfig.Snapshot settings) {
        boolean overloaded = transition == Transition.ENTERED_OVERLOAD;
        wasOverloaded = overloaded;
        ServerLoadSnapshot snapshot = monitor.snapshot();
        if (settings.logTransitions()) {
            Disconnectum.LOGGER.info("Server {} (tick {} ms, lag {} ms)",
                    overloaded ? "overloaded, holding back background work" : "recovered, releasing background work",
                    Math.round(snapshot.smoothedTickMillis()), Math.round(snapshot.smoothedLagMillis()));
        }
        for (BackgroundWorkThrottle throttle : DisconnectumApi.getThrottles()) {
            try {
                if (overloaded) {
                    throttle.onOverloadBegin(server, snapshot);
                } else {
                    throttle.onOverloadEnd(server, snapshot);
                }
            } catch (RuntimeException | LinkageError exception) {
                Disconnectum.LOGGER.error("Throttle {} failed", throttle, exception);
            }
        }
        NeoForge.EVENT_BUS.post(new OverloadStateChangedEvent(server, snapshot, overloaded));
        governor.sweep(settings.threads(), true, overloaded);
    }

    private void runPeriodicHooks(MinecraftServer server) {
        ServerLoadSnapshot snapshot = monitor.snapshot();
        for (BackgroundWorkThrottle throttle : DisconnectumApi.getThrottles()) {
            try {
                throttle.onPeriodicTick(server, snapshot);
            } catch (RuntimeException | LinkageError exception) {
                Disconnectum.LOGGER.error("Throttle {} failed", throttle, exception);
            }
        }
    }
}
