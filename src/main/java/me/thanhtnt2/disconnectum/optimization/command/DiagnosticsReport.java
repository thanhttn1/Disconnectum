package me.thanhtnt2.disconnectum.optimization.command;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import me.thanhtnt2.disconnectum.optimization.compat.CompatRegistry;
import me.thanhtnt2.disconnectum.optimization.compat.MineColoniesThrottle;
import me.thanhtnt2.disconnectum.optimization.config.ChunkyMode;
import me.thanhtnt2.disconnectum.optimization.config.DisconnectumClientConfig;
import me.thanhtnt2.disconnectum.optimization.config.DisconnectumConfig;
import me.thanhtnt2.disconnectum.optimization.monitor.HiccupMeter;
import me.thanhtnt2.disconnectum.optimization.monitor.ServerLoadMonitor;
import me.thanhtnt2.disconnectum.optimization.monitor.StallSensor;
import me.thanhtnt2.disconnectum.optimization.monitor.WatchdogGuard;
import me.thanhtnt2.disconnectum.optimization.network.KeepAliveStats;
import me.thanhtnt2.disconnectum.optimization.network.StallHeartbeatService;
import me.thanhtnt2.disconnectum.optimization.throttle.ChunkyThrottle;
import me.thanhtnt2.disconnectum.optimization.throttle.WorkerThreadGovernor;
import net.minecraft.server.MinecraftServer;

final class DiagnosticsReport {

    private DiagnosticsReport() {
    }

    static List<String> lines(MinecraftServer server,
                              ChunkyThrottle chunky,
                              MineColoniesThrottle mineColonies,
                              WorkerThreadGovernor governor,
                              HiccupMeter hiccups,
                              StallSensor stallSensor) {
        DisconnectumConfig.Snapshot settings = DisconnectumConfig.get();
        ServerLoadMonitor monitor = ServerLoadMonitor.INSTANCE;
        boolean dedicated = server != null && server.isDedicatedServer();
        List<String> lines = new ArrayList<>();

        lines.add("Disconnectum 2.0.0 debug (mod " + (settings.enabled() ? "enabled" : "DISABLED")
                + ", compat: " + CompatRegistry.summary() + ")");
        lines.add(String.format(Locale.ROOT,
                "Monitor: %d ticks, last %.1f ms, %d overload(s), last change %s, stall %d ms (events %d, worst %d ms)",
                monitor.ticksObserved(), monitor.lastTickMillis(), monitor.overloadEntries(),
                sinceText(monitor.lastTransitionWallClockMillis()),
                monitor.currentStallMillis(), stallSensor.stallEvents(), stallSensor.worstStallMillis()));

        long calls = KeepAliveStats.hookCalls();
        lines.add("Keep-alive hook: " + (calls > 0L
                ? "ACTIVE (" + calls + " calls, tracked conns " + StallHeartbeatService.activeConnectionCount() + ")"
                : "NOT CALLED yet (nobody connected yet, or check log for mixin errors)"));
        lines.add("  timeouts " + KeepAliveStats.timeoutsReached()
                + ", forgiven stall " + KeepAliveStats.forgivenStall()
                + ", forgiven closed " + KeepAliveStats.forgivenClosed()
                + ", not forgiven " + KeepAliveStats.notForgiven()
                + ", heartbeats " + KeepAliveStats.heartbeatsSent()
                + ", login ext " + KeepAliveStats.loginExtensions()
                + ", read-timeout adj " + KeepAliveStats.readTimeoutAdjustments());

        if (dedicated) {
            DisconnectumConfig.Watchdog wd = settings.watchdog();
            boolean wdActive = settings.enabled() && wd.enabled() && wd.graceSeconds() > 0;
            String tt20Note = wd.deferToTt20() && CompatRegistry.isTt20Loaded() ? " (deferred to TT20)" : "";
            lines.add("Watchdog grace: " + (wdActive ? "+" + wd.graceSeconds() + " s" : "off") + tt20Note
                    + ", grants " + WatchdogGuard.graceGrants()
                    + ", deadlocks detected " + WatchdogGuard.deadlocksDetected());
        }

        boolean queryChunky = settings.enabled() && settings.chunky().mode() != ChunkyMode.OFF;
        int running = queryChunky ? chunky.runningTaskCount() : -1;
        String capText = DisconnectumConfig.isChunkyRestartRequired()
                ? settings.chunky().maxWorkingCount() + " (pending " + settings.chunky().pendingMaxWorkingCount() + ", restart)"
                : Integer.toString(settings.chunky().maxWorkingCount());
        lines.add("Chunky: mode " + settings.chunky().mode()
                + ", integration " + chunky.bridgeState()
                + ", running " + (running < 0 ? (queryChunky ? "unknown" : "n/a") : running)
                + ", held auto/manual " + chunky.autoHeldCount() + "/" + chunky.manualHeldCount()
                + ", backoff step " + chunky.backoffStep() + " (" + chunky.currentCooldownSeconds() + " s)"
                + ", muted " + (chunky.isMutedNow() ? "yes" : "no")
                + ", cap " + capText);

        if (CompatRegistry.isMineColoniesLoaded() || mineColonies.clampCount() > 0L) {
            boolean mcOn = settings.enabled() && settings.mineColonies().enabled();
            lines.add(String.format(Locale.ROOT,
                    "MineColonies: %s, integration %s, clamps %d, max factor %.2f (last obs %.2f -> %.2f)",
                    mcOn ? "on" : "off", mineColonies.bridgeState(), mineColonies.clampCount(),
                    settings.mineColonies().maxSlownessFactorWhileOverloaded(),
                    mineColonies.lastObservedFactor(), mineColonies.lastClampedFactor()));
        }

        boolean threadsOn = settings.enabled() && settings.threads().enabled();
        int effPrio = governor.lastEffectivePriority() > 0
                ? governor.lastEffectivePriority()
                : settings.threads().workerPriority();
        lines.add("Threads: " + (threadsOn ? "on" : "off")
                + ", " + governor.loweredThreadCount() + " held at prio " + effPrio
                + (governor.isDeferredToThreadTweak() ? " (Worker-Main deferred to ThreadTweak)" : ""));

        if (!dedicated) {
            boolean fastOn = settings.enabled() && DisconnectumClientConfig.get().fastReplyOnRemote();
            lines.add("Client fast keep-alive replies: " + KeepAliveStats.fastReplies()
                    + (fastOn ? "" : " (feature off)")
                    + ", client read timeout " + DisconnectumClientConfig.get().clientReadTimeoutSeconds() + " s");
        }

        lines.add(hiccups.isRunning()
                ? String.format(Locale.ROOT, "Whole-JVM freezes >= %d ms: %d, worst %d ms, last cause: %s",
                        settings.diagnostics().hiccupThresholdMillis(), hiccups.hiccupCount(),
                        hiccups.worstHiccupMillis(), hiccups.lastCause())
                : "Freeze meter: off");
        return lines;
    }

    private static String sinceText(long wallClockMillis) {
        if (wallClockMillis == 0L) {
            return "never";
        }
        return Math.max(0L, (System.currentTimeMillis() - wallClockMillis) / 1000L) + " s ago";
    }
}
