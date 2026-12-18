package me.thanhtnt2.disconnectum.optimization.monitor;

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.lang.management.ThreadMXBean;
import java.util.Arrays;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.BooleanSupplier;

import me.thanhtnt2.disconnectum.optimization.Disconnectum;
import me.thanhtnt2.disconnectum.optimization.config.DisconnectumConfig;

public final class WatchdogGuard {

    public enum Decision { ALLOW_VANILLA, GRANT_GRACE, FORCE_CRASH_DEADLOCK }

    private static final int MAX_STAGNANT_BLOCKED_SAMPLES = 2;
    private static final long RECHECK_STEP_NANOS = 1_000_000_000L;
    private static final long NEW_STALL_GAP_NANOS = 5_000_000_000L;

    private static final LongAdder GRACE_GRANTS = new LongAdder();
    private static final LongAdder DEADLOCKS_DETECTED = new LongAdder();

    private static volatile BooleanSupplier tt20Detector = () -> false;

    private static final Object SAMPLE_LOCK = new Object();
    private static long lastSampledThreadId = -1L;
    private static long lastSampleNanos;
    private static long lastCpuNanos = -1L;
    private static int lastStackHash;
    private static int stagnantBlockedSamples;
    private static boolean loggedCurrentStall;
    private static long lastObservedStallMillis;

    private WatchdogGuard() {
    }

    public static void setTt20Detector(BooleanSupplier detector) {
        tt20Detector = detector != null ? detector : () -> false;
    }

    public static Decision evaluate(DisconnectumConfig.Watchdog config, boolean modEnabled, boolean tt20Loaded,
                                    long stallMillis, long vanillaMaxTickMillis,
                                    boolean jvmDeadlockDetected, boolean threadMakingProgress) {
        if (!modEnabled || !config.enabled() || config.graceSeconds() <= 0) {
            return Decision.ALLOW_VANILLA;
        }
        if (config.deferToTt20() && tt20Loaded) {
            return Decision.ALLOW_VANILLA;
        }
        if (vanillaMaxTickMillis <= 0L || stallMillis <= vanillaMaxTickMillis) {
            return Decision.ALLOW_VANILLA;
        }
        if (jvmDeadlockDetected) {
            return Decision.FORCE_CRASH_DEADLOCK;
        }
        long hardCapMillis = vanillaMaxTickMillis + config.graceSeconds() * 1000L;
        if (stallMillis >= hardCapMillis) {
            return Decision.ALLOW_VANILLA;
        }
        return threadMakingProgress ? Decision.GRANT_GRACE : Decision.ALLOW_VANILLA;
    }

    public static boolean shouldGrantGrace(Thread serverThread, long stallMillis, long vanillaMaxTickMillis) {
        DisconnectumConfig.Snapshot settings = DisconnectumConfig.get();
        if (!settings.enabled() || !settings.watchdog().enabled() || serverThread == null) {
            return false;
        }
        boolean tt20 = tt20Detector.getAsBoolean();
        boolean deadlock = detectDeadlock(serverThread);
        boolean progress = !deadlock && checkProgress(serverThread, stallMillis);
        Decision decision = evaluate(settings.watchdog(), settings.enabled(), tt20,
                stallMillis, vanillaMaxTickMillis, deadlock, progress);
        if (decision == Decision.FORCE_CRASH_DEADLOCK) {
            DEADLOCKS_DETECTED.increment();
            Disconnectum.LOGGER.error("JVM deadlock detected involving server thread after {} ms; letting ServerWatchdog crash",
                    stallMillis);
            return false;
        }
        if (decision == Decision.GRANT_GRACE) {
            GRACE_GRANTS.increment();
            synchronized (SAMPLE_LOCK) {
                if (!loggedCurrentStall) {
                    loggedCurrentStall = true;
                    Disconnectum.LOGGER.warn("Server tick stalled {} ms (limit {} ms), thread still making progress; granting up to +{} s watchdog grace",
                            stallMillis, vanillaMaxTickMillis, settings.watchdog().graceSeconds());
                }
            }
            return true;
        }
        return false;
    }

    // returns shifted threshold in nanos so ServerWatchdog sleeps ~1s before re-checking, or vanillaMaxTickNanos to crash now
    public static long effectiveMaxTickNanos(Thread serverThread, long elapsedNanos, long vanillaMaxTickNanos) {
        if (elapsedNanos <= vanillaMaxTickNanos || vanillaMaxTickNanos <= 0L) {
            return vanillaMaxTickNanos;
        }
        long stallMillis = elapsedNanos / 1_000_000L;
        long vanillaMaxMillis = vanillaMaxTickNanos / 1_000_000L;
        if (!shouldGrantGrace(serverThread, stallMillis, vanillaMaxMillis)) {
            return vanillaMaxTickNanos;
        }
        long hardCapNanos = vanillaMaxTickNanos + DisconnectumConfig.get().watchdog().graceSeconds() * 1_000_000_000L;
        return Math.min(elapsedNanos + RECHECK_STEP_NANOS, hardCapNanos);
    }

    public static long graceGrants() {
        return GRACE_GRANTS.sum();
    }

    public static long deadlocksDetected() {
        return DEADLOCKS_DETECTED.sum();
    }

    public static void reset() {
        GRACE_GRANTS.reset();
        DEADLOCKS_DETECTED.reset();
        synchronized (SAMPLE_LOCK) {
            lastSampledThreadId = -1L;
            lastSampleNanos = 0L;
            lastCpuNanos = -1L;
            lastStackHash = 0;
            stagnantBlockedSamples = 0;
            loggedCurrentStall = false;
            lastObservedStallMillis = 0L;
        }
    }

    private static boolean detectDeadlock(Thread serverThread) {
        try {
            ThreadMXBean mxBean = ManagementFactory.getThreadMXBean();
            long[] deadlocked = mxBean.findDeadlockedThreads();
            if (deadlocked == null || deadlocked.length == 0) {
                return false;
            }
            long targetId = serverThread.threadId();
            for (long id : deadlocked) {
                if (id == targetId) {
                    return true;
                }
            }
            // if another thread pair deadlocked while server thread is blocked/waiting, never mask it
            return serverThread.getState() != Thread.State.RUNNABLE;
        } catch (RuntimeException exception) {
            return false;
        }
    }

    private static boolean checkProgress(Thread serverThread, long stallMillis) {
        ThreadMXBean mxBean = ManagementFactory.getThreadMXBean();
        long id = serverThread.threadId();
        long cpuNanos = mxBean.isThreadCpuTimeSupported() && mxBean.isThreadCpuTimeEnabled()
                ? mxBean.getThreadCpuTime(id)
                : -1L;
        ThreadInfo info = mxBean.getThreadInfo(id, 6);
        int stackHash = info != null ? Arrays.hashCode(info.getStackTrace()) : 0;
        Thread.State state = info != null ? info.getThreadState() : serverThread.getState();

        long nowNanos = System.nanoTime();
        synchronized (SAMPLE_LOCK) {
            boolean newStall = id != lastSampledThreadId
                    || lastSampleNanos == 0L
                    || nowNanos - lastSampleNanos > NEW_STALL_GAP_NANOS
                    || stallMillis < lastObservedStallMillis;
            lastSampleNanos = nowNanos;
            lastObservedStallMillis = stallMillis;
            if (newStall) {
                lastSampledThreadId = id;
                lastCpuNanos = cpuNanos;
                lastStackHash = stackHash;
                stagnantBlockedSamples = state == Thread.State.RUNNABLE ? 0 : 1;
                loggedCurrentStall = false;
                return true;
            }
            boolean cpuAdvanced = cpuNanos >= 0L && lastCpuNanos >= 0L && cpuNanos > lastCpuNanos;
            boolean stackChanged = stackHash != lastStackHash;
            lastCpuNanos = cpuNanos;
            lastStackHash = stackHash;

            if (state == Thread.State.RUNNABLE || cpuAdvanced || stackChanged) {
                stagnantBlockedSamples = 0;
                return true;
            }
            stagnantBlockedSamples++;
            return stagnantBlockedSamples < MAX_STAGNANT_BLOCKED_SAMPLES;
        }
    }
}
