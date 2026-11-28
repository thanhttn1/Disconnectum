package me.thanhtnt2.disconnectum.optimization.network;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.LongAdder;

/**
 * Lightweight counters that prove the keep-alive hooks really run.
 *
 * <p>The server hook is entered once per tick per connected player, so a counter above zero is conclusive
 * evidence that the mixin was applied; zero while someone is connected means it was not.
 * {@link LongAdder} keeps the per-tick increment cheap and safe if several threads ever touch it.
 */
public final class KeepAliveStats {

    private static final LongAdder HOOK_CALLS = new LongAdder();
    private static final LongAdder TIMEOUTS_REACHED = new LongAdder();
    private static final LongAdder FORGIVEN_OWNER = new LongAdder();
    private static final LongAdder FORGIVEN_STALL = new LongAdder();
    private static final LongAdder NOT_FORGIVEN = new LongAdder();
    private static final LongAdder FAST_REPLIES = new LongAdder();
    private static final AtomicBoolean FIRST_CALL_LOGGED = new AtomicBoolean();

    private KeepAliveStats() {
    }

    /** @return {@code true} exactly once, on the very first call, so the caller can log it */
    static boolean recordHookCall() {
        HOOK_CALLS.increment();
        return FIRST_CALL_LOGGED.compareAndSet(false, true);
    }

    static void recordTimeoutReached() {
        TIMEOUTS_REACHED.increment();
    }

    static void recordForgiven(KeepAliveGuard.Verdict verdict) {
        switch (verdict) {
            case FORGIVE_OWNER -> FORGIVEN_OWNER.increment();
            case FORGIVE_STALL -> FORGIVEN_STALL.increment();
            case DISCONNECT -> NOT_FORGIVEN.increment();
        }
    }

    public static void recordFastReply() {
        FAST_REPLIES.increment();
    }

    public static long hookCalls() {
        return HOOK_CALLS.sum();
    }

    public static long timeoutsReached() {
        return TIMEOUTS_REACHED.sum();
    }

    public static long forgivenOwner() {
        return FORGIVEN_OWNER.sum();
    }

    public static long forgivenStall() {
        return FORGIVEN_STALL.sum();
    }

    public static long notForgiven() {
        return NOT_FORGIVEN.sum();
    }

    public static long fastReplies() {
        return FAST_REPLIES.sum();
    }
}
