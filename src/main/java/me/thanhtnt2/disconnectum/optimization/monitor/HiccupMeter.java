package me.thanhtnt2.disconnectum.optimization.monitor;

import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;

import me.thanhtnt2.disconnectum.optimization.Disconnectum;
import me.thanhtnt2.disconnectum.optimization.config.DisconnectumConfig;

public final class HiccupMeter {

    private static final long SLEEP_MILLIS = 20L;
    private static final long LOG_INTERVAL_MILLIS = 30_000L;
    private static final long STOP_JOIN_MILLIS = 200L;

    private final LongAdder hiccupCount = new LongAdder();
    private final AtomicLong worstHiccupMillis = new AtomicLong();
    private volatile long lastHiccupMillis;
    private volatile String lastCause = "none";
    private volatile boolean running;
    private volatile Thread activeThread;

    public synchronized void start() {
        if (running) {
            return;
        }
        running = true;
        Thread worker = new Thread(this::measureLoop, "Disconnectum-Hiccup");
        worker.setDaemon(true);
        activeThread = worker;
        worker.start();
    }

    public synchronized void stop() {
        running = false;
        Thread worker = activeThread;
        activeThread = null;
        if (worker != null) {
            worker.interrupt();
            if (worker != Thread.currentThread()) {
                try {
                    worker.join(STOP_JOIN_MILLIS);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
            }
        }
    }

    public void reset() {
        hiccupCount.reset();
        worstHiccupMillis.set(0L);
        lastHiccupMillis = 0L;
        lastCause = "none";
    }

    public boolean isRunning() {
        return running;
    }

    public long hiccupCount() {
        return hiccupCount.sum();
    }

    public long worstHiccupMillis() {
        return worstHiccupMillis.get();
    }

    public long lastHiccupMillis() {
        return lastHiccupMillis;
    }

    public String lastCause() {
        return lastCause;
    }

    private void measureLoop() {
        Thread self = Thread.currentThread();
        long lastGcMillis = totalStwGcMillis();
        long lastLogMillis = 0L;
        long worstSinceLog = 0L;
        String causeOfWorst = "none";
        while (running && activeThread == self && !self.isInterrupted()) {
            long before = System.nanoTime();
            try {
                Thread.sleep(SLEEP_MILLIS);
            } catch (InterruptedException interrupted) {
                return;
            }
            if (!running || activeThread != self) {
                return;
            }
            long nowNanos = System.nanoTime();
            long overshootMillis = (nowNanos - before) / 1_000_000L - SLEEP_MILLIS;
            long gcMillis = totalStwGcMillis();
            long gcDelta = Math.max(0L, gcMillis - lastGcMillis);
            lastGcMillis = gcMillis;

            int threshold = DisconnectumConfig.get().diagnostics().hiccupThresholdMillis();
            if (overshootMillis < threshold) {
                continue;
            }
            String cause = classifyCause(overshootMillis, gcDelta);
            hiccupCount.increment();
            lastHiccupMillis = overshootMillis;
            lastCause = cause;
            worstHiccupMillis.accumulateAndGet(overshootMillis, Math::max);
            ServerLoadMonitor.INSTANCE.recordJvmHiccup(overshootMillis, nowNanos);

            if (overshootMillis > worstSinceLog) {
                worstSinceLog = overshootMillis;
                causeOfWorst = cause;
            }
            long now = System.currentTimeMillis();
            if (now - lastLogMillis >= LOG_INTERVAL_MILLIS) {
                lastLogMillis = now;
                Disconnectum.LOGGER.warn("The whole game froze for {} ms, cause: {}", worstSinceLog, causeOfWorst);
                worstSinceLog = 0L;
            }
        }
    }

    static String classifyCause(long overshootMillis, long stwGcDeltaMillis) {
        return stwGcDeltaMillis * 2L >= overshootMillis
                ? "garbage collection"
                : "system (memory swapping, CPU starvation or JVM safepoint)";
    }

    // exclude concurrent cycle beans (G1 Concurrent GC, ZGC Cycles, Shenandoah Cycles) so they don't mask OS stalls
    static boolean isStwPauseCollector(String beanName) {
        if (beanName == null || beanName.isBlank()) {
            return false;
        }
        String lower = beanName.toLowerCase(Locale.ROOT);
        if (lower.contains("concurrent") || lower.contains("cycles")) {
            return false;
        }
        return true;
    }

    private static long totalStwGcMillis() {
        long total = 0L;
        for (GarbageCollectorMXBean bean : ManagementFactory.getGarbageCollectorMXBeans()) {
            if (!isStwPauseCollector(bean.getName())) {
                continue;
            }
            long time = bean.getCollectionTime();
            if (time > 0L) {
                total += time;
            }
        }
        return total;
    }
}
