package me.thanhtnt2.disconnectum.optimization.network;

import me.thanhtnt2.disconnectum.optimization.Disconnectum;
import me.thanhtnt2.disconnectum.optimization.config.DisconnectumConfig;
import me.thanhtnt2.disconnectum.optimization.monitor.ServerLoadMonitor;

/**
 * Decides whether a vanilla keep-alive timeout is a real network failure or just lag.
 *
 * <p>Vanilla sends a keep-alive every 15 s and disconnects a player ("Timed out") when the reply has not been
 * processed 15 s later. The reply is handled as a task on the <em>server thread</em>, and the server only runs
 * queued tasks between ticks. So a reply can only be stuck unprocessed for 15 s when one single tick (or task
 * drain) covered that whole time. The check therefore asks: <i>has the tick that is running right now been
 * running for almost the entire waiting time?</i> If so the server thread never had a chance to look at the
 * reply, and the timeout is postponed. If ticks kept completing in between, the silence is real and vanilla
 * behaviour is kept.
 *
 * <p>Called from the server thread (via the keep-alive mixin) only.
 */
public final class KeepAliveGuard {

    /** Vanilla's keep-alive timeout; the mixin only asks us once this much time has passed. */
    public static final long VANILLA_TIMEOUT_MILLIS = 15_000L;

    /**
     * Time a healthy client needs to answer. A reply that arrived before the current tick started was already
     * processed (the pending flag would be cleared), so only the first moments of the waiting time can hide one.
     */
    static final double REPLY_ALLOWANCE_MILLIS = 2_000.0D;

    /** What to do with a timeout that is about to fire. */
    public enum Verdict { FORGIVE_OWNER, FORGIVE_STALL, DISCONNECT }

    private KeepAliveGuard() {
    }

    /** Called at the start of the hook; logs once so the log proves the mixin is applied. */
    public static void recordHookCall() {
        if (KeepAliveStats.recordHookCall()) {
            Disconnectum.LOGGER.info("Keep-alive hook is active (first call from the server thread)");
        }
    }

    /**
     * @param isSingleplayerOwner   whether the connection belongs to the integrated server's host
     * @param millisSinceKeepAlive  how long the current keep-alive has been waiting for its reply
     * @return {@code true} when the timeout must be postponed instead of disconnecting the player
     */
    public static boolean shouldForgiveTimeout(boolean isSingleplayerOwner, long millisSinceKeepAlive) {
        KeepAliveStats.recordTimeoutReached();
        DisconnectumConfig.Settings settings = DisconnectumConfig.get();
        Verdict verdict = settings.enabled()
                ? evaluate(settings.keepAlive(), isSingleplayerOwner,
                        ServerLoadMonitor.INSTANCE.currentTickElapsedMillis(), millisSinceKeepAlive)
                : Verdict.DISCONNECT;
        KeepAliveStats.recordForgiven(verdict);
        return verdict != Verdict.DISCONNECT;
    }

    /** Pure decision, kept free of any Minecraft or global state so it can be unit tested. */
    static Verdict evaluate(DisconnectumConfig.KeepAlive config, boolean isSingleplayerOwner,
                            double currentTickElapsedMillis, long millisSinceKeepAlive) {
        if (isSingleplayerOwner && config.forgiveSingleplayerOwner()) {
            return Verdict.FORGIVE_OWNER;
        }
        boolean longTick = currentTickElapsedMillis >= config.serverStallMillis();
        boolean tickCoversWaiting = currentTickElapsedMillis + REPLY_ALLOWANCE_MILLIS >= millisSinceKeepAlive;
        if (config.forgiveServerStalls() && longTick && tickCoversWaiting) {
            return Verdict.FORGIVE_STALL;
        }
        return Verdict.DISCONNECT;
    }
}
