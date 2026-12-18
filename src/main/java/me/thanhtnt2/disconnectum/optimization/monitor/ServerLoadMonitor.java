package me.thanhtnt2.disconnectum.optimization.monitor;

import java.util.Arrays;

import me.thanhtnt2.disconnectum.optimization.api.ServerLoadSnapshot;
import me.thanhtnt2.disconnectum.optimization.api.ServerLoadView;
import me.thanhtnt2.disconnectum.optimization.config.DisconnectumConfig;

public final class ServerLoadMonitor implements ServerLoadView {

    public static final ServerLoadMonitor INSTANCE = new ServerLoadMonitor();

    public enum Transition { NONE, ENTERED_OVERLOAD, LEFT_OVERLOAD }

    private static final long TARGET_TICK_NANOS = 50_000_000L;
    private static final double NANOS_PER_MILLI = 1_000_000.0D;
    private static final double PEAK_DECAY_PER_TICK = 0.98D;
    private static final double STALL_RECORD_MIN_MILLIS = 250.0D;
    private static final long LIVE_STALL_MIN_MILLIS = 500L;
    private static final int STALL_RING_SIZE = 64;

    private volatile boolean inTick;
    private volatile long tickStartNanos;
    private volatile long lastProgressNanos;
    private volatile long externalStallMillis;
    private volatile boolean paused;
    private volatile ServerLoadSnapshot snapshot = ServerLoadSnapshot.IDLE;

    private boolean hasPreviousTickStart;
    private long previousTickStartNanos;
    private boolean hasLastTickEnd;
    private long lastTickEndNanos;
    private boolean interTickSpike;
    private double smoothedTickMillis;
    private double smoothedLagMillis;
    private double peakTickMillis;

    private boolean overloaded;
    private long overloadedSinceNanos;
    private int calmTicks;
    private boolean holdActive;
    private long holdUntilNanos;

    private volatile long ticksObserved;
    private volatile double lastTickMillis;
    private volatile int overloadEntries;
    private volatile long lastTransitionWallClockMillis;

    // fixed ring of [startNanos, endNanos] for slow ticks, inter-tick stalls, and JVM hiccups
    private final Object stallRingLock = new Object();
    private final long[] stallStarts = new long[STALL_RING_SIZE];
    private final long[] stallEnds = new long[STALL_RING_SIZE];
    private int stallWriteIdx;
    private int stallCount;

    private ServerLoadMonitor() {
    }

    @Override
    public ServerLoadSnapshot snapshot() {
        return snapshot;
    }

    @Override
    public long currentStallMillis() {
        return currentStallMillis(System.nanoTime());
    }

    @Override
    public boolean isStalling() {
        return currentStallMillis() >= LIVE_STALL_MIN_MILLIS;
    }

    public long currentStallMillis(long nowNanos) {
        if (paused) {
            return 0L;
        }
        long live = 0L;
        long progress = lastProgressNanos;
        if (progress != 0L) {
            long elapsed = (nowNanos - progress) / 1_000_000L;
            if (elapsed >= LIVE_STALL_MIN_MILLIS) {
                live = elapsed;
            }
        }
        long ext = externalStallMillis;
        return Math.max(live, ext >= LIVE_STALL_MIN_MILLIS ? ext : 0L);
    }

    public double currentTickElapsedMillis() {
        if (!inTick) {
            return 0.0D;
        }
        // read start before nanoTime so a concurrent tick rollover can't yield a negative delta
        long start = tickStartNanos;
        if (!inTick) {
            return 0.0D;
        }
        long elapsed = System.nanoTime() - start;
        return elapsed > 0L ? elapsed / NANOS_PER_MILLI : 0.0D;
    }

    public long ticksObserved() {
        return ticksObserved;
    }

    public double lastTickMillis() {
        return lastTickMillis;
    }

    public int overloadEntries() {
        return overloadEntries;
    }

    public long lastTransitionWallClockMillis() {
        return lastTransitionWallClockMillis;
    }

    public boolean isPaused() {
        return paused;
    }

    public void markServerStarted(long nowNanos) {
        lastProgressNanos = nowNanos;
        externalStallMillis = 0L;
        paused = false;
    }

    public void markPaused(boolean isPaused) {
        this.paused = isPaused;
        if (isPaused) {
            externalStallMillis = 0L;
        }
    }

    public void updateExternalStall(long stallMillis, long nowNanos) {
        if (paused) {
            externalStallMillis = 0L;
            return;
        }
        externalStallMillis = Math.max(0L, stallMillis);
    }

    public void recordJvmHiccup(long durationMillis, long endNanos) {
        if (durationMillis <= 0L) {
            return;
        }
        long startNanos = endNanos - durationMillis * 1_000_000L;
        recordStallInterval(startNanos, endNanos);
    }

    public long recentStallMillis(long windowMillis) {
        return recentStallMillis(windowMillis, System.nanoTime());
    }

    // union of recorded stall intervals + active stall inside [now - window, now] to avoid double-counting overlapping GC/ticks
    public long recentStallMillis(long windowMillis, long nowNanos) {
        if (windowMillis <= 0L) {
            return 0L;
        }
        long windowNanos = windowMillis * 1_000_000L;
        long windowStart = nowNanos - windowNanos;

        long[] starts;
        long[] ends;
        int n = 0;

        synchronized (stallRingLock) {
            int cap = stallCount + 1;
            starts = new long[cap];
            ends = new long[cap];
            for (int i = 0; i < stallCount; i++) {
                long s = stallStarts[i];
                long e = stallEnds[i];
                if (e - windowStart <= 0L || nowNanos - s <= 0L) {
                    continue;
                }
                long cs = s - windowStart < 0L ? windowStart : s;
                long ce = nowNanos - e < 0L ? nowNanos : e;
                if (ce - cs > 0L) {
                    starts[n] = cs;
                    ends[n] = ce;
                    n++;
                }
            }
        }

        long activeMs = currentStallMillis(nowNanos);
        if (activeMs > 0L) {
            long as = nowNanos - activeMs * 1_000_000L;
            long cs = as - windowStart < 0L ? windowStart : as;
            if (nowNanos - cs > 0L) {
                starts[n] = cs;
                ends[n] = nowNanos;
                n++;
            }
        }

        if (n == 0) {
            return 0L;
        }
        // insertion sort by start relative to windowStart (overflow-safe for negative nanoTime)
        for (int i = 1; i < n; i++) {
            long ks = starts[i];
            long ke = ends[i];
            int j = i - 1;
            while (j >= 0 && (starts[j] - ks) > 0L) {
                starts[j + 1] = starts[j];
                ends[j + 1] = ends[j];
                j--;
            }
            starts[j + 1] = ks;
            ends[j + 1] = ke;
        }

        long totalNanos = 0L;
        long curS = starts[0];
        long curE = ends[0];
        for (int i = 1; i < n; i++) {
            if (starts[i] - curE <= 0L) {
                if (ends[i] - curE > 0L) {
                    curE = ends[i];
                }
            } else {
                totalNanos += curE - curS;
                curS = starts[i];
                curE = ends[i];
            }
        }
        totalNanos += curE - curS;
        return Math.min(windowMillis, totalNanos / 1_000_000L);
    }

    public void onTickStart(long nowNanos, DisconnectumConfig.Monitor config) {
        onTickStart(nowNanos, config, TARGET_TICK_NANOS, false, false);
    }

    public void onTickStart(long nowNanos, DisconnectumConfig.Monitor config,
                            long targetTickNanos, boolean pausedGap, boolean sprinting) {
        paused = false;
        externalStallMillis = 0L;
        interTickSpike = false;

        long effectiveTarget = targetTickNanos > 0L ? targetTickNanos : TARGET_TICK_NANOS;
        if (hasPreviousTickStart && !pausedGap && !sprinting) {
            long loopNanos = nowNanos - previousTickStartNanos;
            double rawLagMillis = (loopNanos - effectiveTarget) / NANOS_PER_MILLI;
            // cap rather than drop so sustained >2s inter-tick stalls (Chunky/autosave) still trigger overload
            double cappedLag = Math.min(rawLagMillis, config.lagSampleCapMillis());
            smoothedLagMillis = Math.max(0.0D, smooth(smoothedLagMillis, cappedLag, config.smoothingFactor()));

            if (hasLastTickEnd) {
                long interTickNanos = nowNanos - lastTickEndNanos;
                double interTickMillis = interTickNanos / NANOS_PER_MILLI;
                if (interTickMillis >= STALL_RECORD_MIN_MILLIS && interTickNanos > effectiveTarget * 2L) {
                    recordStallInterval(lastTickEndNanos, nowNanos);
                }
                if (interTickMillis >= config.spikeTickMillis()) {
                    interTickSpike = true;
                }
            }
        }

        hasPreviousTickStart = true;
        previousTickStartNanos = nowNanos;
        tickStartNanos = nowNanos;
        lastProgressNanos = nowNanos;
        inTick = true;
    }

    public Transition onTickEnd(long nowNanos, DisconnectumConfig.Monitor config) {
        if (!inTick) {
            return Transition.NONE;
        }
        double tickMillis = Math.max(0.0D, (nowNanos - tickStartNanos) / NANOS_PER_MILLI);
        inTick = false;
        lastTickEndNanos = nowNanos;
        hasLastTickEnd = true;
        lastProgressNanos = nowNanos;
        externalStallMillis = 0L;

        if (tickMillis >= STALL_RECORD_MIN_MILLIS) {
            recordStallInterval(tickStartNanos, nowNanos);
        }

        ticksObserved++;
        lastTickMillis = tickMillis;
        smoothedTickMillis = smooth(smoothedTickMillis, tickMillis, config.smoothingFactor());
        peakTickMillis = Math.max(peakTickMillis * PEAK_DECAY_PER_TICK, tickMillis);

        boolean spike = interTickSpike || tickMillis >= config.spikeTickMillis();
        interTickSpike = false;

        Transition transition = evaluate(nowNanos, spike, config);
        publish(nowNanos);
        return transition;
    }

    public Transition beginStartupGrace(long nowNanos, long durationMillis) {
        holdActive = true;
        holdUntilNanos = nowNanos + durationMillis * 1_000_000L;
        lastProgressNanos = nowNanos;
        if (overloaded) {
            return Transition.NONE;
        }
        enterOverload(nowNanos);
        publish(nowNanos);
        return Transition.ENTERED_OVERLOAD;
    }

    public void reset() {
        inTick = false;
        tickStartNanos = 0L;
        lastProgressNanos = 0L;
        externalStallMillis = 0L;
        paused = false;
        hasPreviousTickStart = false;
        previousTickStartNanos = 0L;
        hasLastTickEnd = false;
        lastTickEndNanos = 0L;
        interTickSpike = false;
        smoothedTickMillis = 0.0D;
        smoothedLagMillis = 0.0D;
        peakTickMillis = 0.0D;
        overloaded = false;
        overloadedSinceNanos = 0L;
        calmTicks = 0;
        holdActive = false;
        holdUntilNanos = 0L;
        ticksObserved = 0L;
        lastTickMillis = 0.0D;
        overloadEntries = 0;
        lastTransitionWallClockMillis = 0L;
        snapshot = ServerLoadSnapshot.IDLE;
        synchronized (stallRingLock) {
            Arrays.fill(stallStarts, 0L);
            Arrays.fill(stallEnds, 0L);
            stallWriteIdx = 0;
            stallCount = 0;
        }
    }

    private void recordStallInterval(long startNanos, long endNanos) {
        if (endNanos - startNanos <= 0L) {
            return;
        }
        synchronized (stallRingLock) {
            stallStarts[stallWriteIdx] = startNanos;
            stallEnds[stallWriteIdx] = endNanos;
            stallWriteIdx = (stallWriteIdx + 1) % STALL_RING_SIZE;
            if (stallCount < STALL_RING_SIZE) {
                stallCount++;
            }
        }
    }

    private Transition evaluate(long nowNanos, boolean spike, DisconnectumConfig.Monitor config) {
        if (!overloaded) {
            boolean pressure = spike
                    || smoothedTickMillis >= config.enterTickMillis()
                    || smoothedLagMillis >= config.enterLagMillis();
            if (!pressure) {
                return Transition.NONE;
            }
            enterOverload(nowNanos);
            return Transition.ENTERED_OVERLOAD;
        }

        double exitTick = Math.min(config.exitTickMillis(), config.enterTickMillis());
        double exitLag = Math.min(config.exitLagMillis(), config.enterLagMillis());
        boolean calm = !spike && smoothedTickMillis < exitTick && smoothedLagMillis < exitLag;
        calmTicks = calm ? calmTicks + 1 : 0;

        boolean heldLongEnough = nowNanos - overloadedSinceNanos >= config.minThrottleMillis() * 1_000_000L;
        boolean holdOver = !holdActive || nowNanos - holdUntilNanos >= 0L;
        if (calmTicks < config.recoveryTicks() || !heldLongEnough || !holdOver) {
            return Transition.NONE;
        }
        overloaded = false;
        holdActive = false;
        lastTransitionWallClockMillis = System.currentTimeMillis();
        return Transition.LEFT_OVERLOAD;
    }

    private void enterOverload(long nowNanos) {
        overloaded = true;
        overloadedSinceNanos = nowNanos;
        calmTicks = 0;
        overloadEntries++;
        lastTransitionWallClockMillis = System.currentTimeMillis();
    }

    private void publish(long nowNanos) {
        long overloadedForMillis = overloaded ? Math.max(0L, (nowNanos - overloadedSinceNanos) / 1_000_000L) : 0L;
        snapshot = new ServerLoadSnapshot(smoothedTickMillis, smoothedLagMillis, peakTickMillis,
                overloaded, overloadedForMillis);
    }

    private static double smooth(double previous, double sample, double factor) {
        return previous + (sample - previous) * factor;
    }
}
