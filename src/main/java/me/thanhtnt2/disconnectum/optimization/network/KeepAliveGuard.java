package me.thanhtnt2.disconnectum.optimization.network;

import me.thanhtnt2.disconnectum.optimization.Disconnectum;
import me.thanhtnt2.disconnectum.optimization.config.DisconnectumConfig;
import me.thanhtnt2.disconnectum.optimization.monitor.ServerLoadMonitor;

public final class KeepAliveGuard {

    public static final long POST_STALL_REPLY_WINDOW_MILLIS = 5_000L;
    private static final long MIN_RECENT_WINDOW_MILLIS = 15_000L;
    private static final long RECOVERY_CALM_STALL_CEILING_MILLIS = 1_000L;

    public enum Verdict { FORGIVE_STALL, FORGIVE_CLOSED, DISCONNECT }

    private KeepAliveGuard() {
    }

    public static void recordHookCall() {
        if (KeepAliveStats.recordHookCall()) {
            Disconnectum.LOGGER.info("Keep-alive guard active");
        }
    }

    public static boolean shouldForgiveKeepAlive(boolean isSingleplayerOwner, long waitMillis,
                                                 KeepAliveChallengeRing ring, long nowMillis) {
        if (isSingleplayerOwner) {
            return true;
        }
        DisconnectumConfig.Snapshot settings = DisconnectumConfig.get();
        long graceElapsed = ring.graceElapsedMillis(nowMillis);
        long windowMillis = Math.max(waitMillis, MIN_RECENT_WINDOW_MILLIS);
        long currentStall = ServerLoadMonitor.INSTANCE.currentStallMillis();
        long recentStall = ServerLoadMonitor.INSTANCE.recentStallMillis(windowMillis);
        long recentRecoveryStall = ServerLoadMonitor.INSTANCE.recentStallMillis(POST_STALL_REPLY_WINDOW_MILLIS);

        Verdict verdict = evaluate(settings.enabled(), settings.keepAlive(),
                currentStall, recentStall, recentRecoveryStall, graceElapsed, false);
        if (verdict == Verdict.FORGIVE_STALL) {
            if (ring.beginGraceIfAbsent(nowMillis)) {
                KeepAliveStats.recordTimeoutReached();
                KeepAliveStats.recordForgiven(verdict);
            }
            return true;
        }
        ring.clearGrace();
        KeepAliveStats.recordTimeoutReached();
        KeepAliveStats.recordForgiven(Verdict.DISCONNECT);
        return false;
    }

    public static boolean shouldForgiveClosedTimeout(boolean isSingleplayerOwner, long waitMillis,
                                                     KeepAliveChallengeRing ring, long nowMillis) {
        if (isSingleplayerOwner) {
            return true;
        }
        DisconnectumConfig.Snapshot settings = DisconnectumConfig.get();
        long graceElapsed = ring.closedGraceElapsedMillis(nowMillis);
        long windowMillis = Math.max(waitMillis, MIN_RECENT_WINDOW_MILLIS);
        long currentStall = ServerLoadMonitor.INSTANCE.currentStallMillis();
        long recentStall = ServerLoadMonitor.INSTANCE.recentStallMillis(windowMillis);
        long recentRecoveryStall = ServerLoadMonitor.INSTANCE.recentStallMillis(POST_STALL_REPLY_WINDOW_MILLIS);

        Verdict verdict = evaluate(settings.enabled(), settings.keepAlive(),
                currentStall, recentStall, recentRecoveryStall, graceElapsed, true);
        if (verdict == Verdict.FORGIVE_CLOSED) {
            if (ring.beginClosedGraceIfAbsent(nowMillis)) {
                KeepAliveStats.recordTimeoutReached();
                KeepAliveStats.recordForgiven(verdict);
            }
            return true;
        }
        ring.clearClosedGrace();
        KeepAliveStats.recordTimeoutReached();
        KeepAliveStats.recordForgiven(Verdict.DISCONNECT);
        return false;
    }

    public static Verdict evaluate(boolean modEnabled, DisconnectumConfig.KeepAlive config,
                                   long currentStallMillis, long recentStallMillis,
                                   long recentRecoveryStallMillis, long graceElapsedMillis,
                                   boolean closedTransition) {
        if (!modEnabled || !config.forgiveServerStalls()) {
            return Verdict.DISCONNECT;
        }
        long maxGraceMillis = config.maxStallGraceSeconds() * 1000L;
        if (maxGraceMillis <= 0L || graceElapsedMillis >= maxGraceMillis) {
            return Verdict.DISCONNECT;
        }
        long effectiveStall = Math.max(Math.max(0L, currentStallMillis), Math.max(0L, recentStallMillis));
        if (effectiveStall < config.serverStallMillis()) {
            return Verdict.DISCONNECT;
        }
        // monolithic freeze beyond maxStallGraceSeconds already exceeded the hard cap
        if (effectiveStall > maxGraceMillis) {
            return Verdict.DISCONNECT;
        }
        // once server has been calm for a full reply window after grace started, reap silent dead peers
        if (graceElapsedMillis >= POST_STALL_REPLY_WINDOW_MILLIS
                && currentStallMillis <= 0L
                && recentRecoveryStallMillis < RECOVERY_CALM_STALL_CEILING_MILLIS) {
            return Verdict.DISCONNECT;
        }
        return closedTransition ? Verdict.FORGIVE_CLOSED : Verdict.FORGIVE_STALL;
    }
}
