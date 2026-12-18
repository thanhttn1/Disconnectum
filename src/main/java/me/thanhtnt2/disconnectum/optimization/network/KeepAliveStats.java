package me.thanhtnt2.disconnectum.optimization.network;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.LongAdder;

public final class KeepAliveStats {

    private static final LongAdder HOOK_CALLS = new LongAdder();
    private static final LongAdder TIMEOUTS_REACHED = new LongAdder();
    private static final LongAdder FORGIVEN_STALL = new LongAdder();
    private static final LongAdder FORGIVEN_CLOSED = new LongAdder();
    private static final LongAdder NOT_FORGIVEN = new LongAdder();
    private static final LongAdder HEARTBEATS_SENT = new LongAdder();
    private static final LongAdder LOGIN_EXTENSIONS = new LongAdder();
    private static final LongAdder FAST_REPLIES = new LongAdder();
    private static final LongAdder READ_TIMEOUT_ADJUSTMENTS = new LongAdder();
    private static final AtomicBoolean FIRST_CALL_LOGGED = new AtomicBoolean();

    private KeepAliveStats() {
    }

    static boolean recordHookCall() {
        HOOK_CALLS.increment();
        return FIRST_CALL_LOGGED.compareAndSet(false, true);
    }

    static void recordTimeoutReached() {
        TIMEOUTS_REACHED.increment();
    }

    static void recordForgiven(KeepAliveGuard.Verdict verdict) {
        switch (verdict) {
            case FORGIVE_STALL -> FORGIVEN_STALL.increment();
            case FORGIVE_CLOSED -> FORGIVEN_CLOSED.increment();
            case DISCONNECT -> NOT_FORGIVEN.increment();
        }
    }

    public static void recordHeartbeatSent() {
        HEARTBEATS_SENT.increment();
    }

    public static void recordLoginExtension() {
        LOGIN_EXTENSIONS.increment();
    }

    public static void recordFastReply() {
        FAST_REPLIES.increment();
    }

    public static void recordReadTimeoutAdjusted() {
        READ_TIMEOUT_ADJUSTMENTS.increment();
    }

    public static void reset() {
        HOOK_CALLS.reset();
        TIMEOUTS_REACHED.reset();
        FORGIVEN_STALL.reset();
        FORGIVEN_CLOSED.reset();
        NOT_FORGIVEN.reset();
        HEARTBEATS_SENT.reset();
        LOGIN_EXTENSIONS.reset();
        FAST_REPLIES.reset();
        READ_TIMEOUT_ADJUSTMENTS.reset();
        FIRST_CALL_LOGGED.set(false);
    }

    public static long hookCalls() {
        return HOOK_CALLS.sum();
    }

    public static long timeoutsReached() {
        return TIMEOUTS_REACHED.sum();
    }

    public static long forgivenStall() {
        return FORGIVEN_STALL.sum();
    }

    public static long forgivenClosed() {
        return FORGIVEN_CLOSED.sum();
    }

    public static long notForgiven() {
        return NOT_FORGIVEN.sum();
    }

    public static long heartbeatsSent() {
        return HEARTBEATS_SENT.sum();
    }

    public static long loginExtensions() {
        return LOGIN_EXTENSIONS.sum();
    }

    public static long fastReplies() {
        return FAST_REPLIES.sum();
    }

    public static long readTimeoutAdjustments() {
        return READ_TIMEOUT_ADJUSTMENTS.sum();
    }
}
