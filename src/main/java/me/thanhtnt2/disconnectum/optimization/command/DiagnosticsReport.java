package me.thanhtnt2.disconnectum.optimization.command;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import me.thanhtnt2.disconnectum.optimization.config.DisconnectumConfig;
import me.thanhtnt2.disconnectum.optimization.monitor.HiccupMeter;
import me.thanhtnt2.disconnectum.optimization.monitor.ServerLoadMonitor;
import me.thanhtnt2.disconnectum.optimization.network.KeepAliveStats;
import me.thanhtnt2.disconnectum.optimization.throttle.ChunkyThrottle;
import me.thanhtnt2.disconnectum.optimization.throttle.WorkerThreadGovernor;

/**
 * Builds the text of {@code /disconnectum debug}: which parts of the mod are really working.
 *
 * <p>Every line is backed by a counter or a state that the part itself updates, never by guessing from the
 * fact that a class was loaded.
 */
final class DiagnosticsReport {

    private DiagnosticsReport() {
    }

    static List<String> lines(ChunkyThrottle chunky, WorkerThreadGovernor governor, HiccupMeter hiccups) {
        DisconnectumConfig.Settings settings = DisconnectumConfig.get();
        ServerLoadMonitor monitor = ServerLoadMonitor.INSTANCE;
        List<String> lines = new ArrayList<>();

        lines.add("Disconnectum debug (mod " + (settings.enabled() ? "enabled" : "DISABLED") + ")");
        lines.add(String.format(Locale.ROOT, "Monitor: %d ticks seen, last tick %.1f ms, %d overload period(s), last change %s",
                monitor.ticksObserved(), monitor.lastTickMillis(), monitor.overloadEntries(),
                sinceText(monitor.lastTransitionWallClockMillis())));

        long calls = KeepAliveStats.hookCalls();
        lines.add("Keep-alive hook: " + (calls > 0
                ? "ACTIVE (" + calls + " calls)"
                : "NOT CALLED yet (mixin not applied, or nobody has been connected; check the log for FAILED during APPLY)"));
        lines.add("  timeouts reached " + KeepAliveStats.timeoutsReached()
                + ", forgiven (owner) " + KeepAliveStats.forgivenOwner()
                + ", forgiven (stuck tick) " + KeepAliveStats.forgivenStall()
                + ", not forgiven " + KeepAliveStats.notForgiven());

        int running = chunky.runningTaskCount();
        lines.add("Chunky: mode " + settings.chunky().mode() + ", integration " + chunky.bridgeState()
                + ", running tasks " + (running < 0 ? "unknown" : running)
                + ", held by Disconnectum " + chunky.heldWorlds().size()
                + ", warnings muted " + (chunky.isMutedNow() ? "yes" : "no"));

        lines.add("Threads: " + (settings.threads().enabled() ? "on" : "off") + ", "
                + governor.loweredThreadCount() + " thread(s) held at priority " + settings.threads().workerPriority());

        lines.add("Fast keep-alive replies sent (client): " + KeepAliveStats.fastReplies()
                + (settings.keepAlive().fastReplyOnRemote() ? "" : " (feature off)"));

        lines.add(hiccups.isRunning()
                ? String.format(Locale.ROOT, "Whole-game freezes >= %d ms: %d, worst %d ms, last cause: %s",
                        settings.diagnostics().hiccupThresholdMillis(), hiccups.hiccupCount(),
                        hiccups.worstHiccupMillis(), hiccups.lastCause())
                : "Freeze meter: off");
        return lines;
    }

    private static String sinceText(long wallClockMillis) {
        if (wallClockMillis == 0L) {
            return "never";
        }
        return (System.currentTimeMillis() - wallClockMillis) / 1000L + " s ago";
    }
}
