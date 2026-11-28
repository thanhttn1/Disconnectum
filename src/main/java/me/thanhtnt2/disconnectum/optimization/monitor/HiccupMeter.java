package me.thanhtnt2.disconnectum.optimization.monitor;

import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.util.concurrent.atomic.LongAdder;

import me.thanhtnt2.disconnectum.optimization.Disconnectum;
import me.thanhtnt2.disconnectum.optimization.config.DisconnectumConfig;

/**
 * Notices when the <em>whole game</em> freezes, as opposed to the server merely being busy.
 *
 * <p>A daemon thread sleeps for a few milliseconds in a loop and measures how much later than planned it wakes up.
 * When every thread is stopped at once (a long garbage collection, Windows swapping memory to disk, the CPU
 * being taken by another program) that thread oversleeps too, even though the server tick looks innocent.
 * The garbage collectors' own accounting is used to tell a GC pause from everything else.
 *
 * <p>Pausing Chunky cannot fix such freezes, so this class only measures and reports; it never changes behaviour.
 *
 * <h2>Thread safety</h2>
 * The measuring thread is the only writer of the volatile result fields. Start and stop are called from the
 * server thread; a stop request is a volatile flag plus an interrupt.
 */
public final class HiccupMeter {

    private static final long SLEEP_MILLIS = 20L;
    private static final long LOG_INTERVAL_MILLIS = 30_000L;

    private final LongAdder hiccupCount = new LongAdder();
    private volatile long worstHiccupMillis;
    private volatile long lastHiccupMillis;
    private volatile String lastCause = "none";
    private volatile boolean running;
    private Thread thread;

    /** Starts the measuring thread; does nothing when it is already running. */
    public synchronized void start() {
        if (running) {
            return;
        }
        running = true;
        thread = new Thread(this::measureLoop, "Disconnectum-Hiccup");
        thread.setDaemon(true);
        thread.start();
    }

    public synchronized void stop() {
        running = false;
        if (thread != null) {
            thread.interrupt();
            thread = null;
        }
    }

    public boolean isRunning() {
        return running;
    }

    public long hiccupCount() {
        return hiccupCount.sum();
    }

    public long worstHiccupMillis() {
        return worstHiccupMillis;
    }

    public long lastHiccupMillis() {
        return lastHiccupMillis;
    }

    public String lastCause() {
        return lastCause;
    }

    private void measureLoop() {
        long lastGcMillis = totalGcMillis();
        long lastLogMillis = 0L;
        long worstSinceLog = 0L;
        String causeOfWorst = "none";
        while (running) {
            long before = System.nanoTime();
            try {
                Thread.sleep(SLEEP_MILLIS);
            } catch (InterruptedException interrupted) {
                return;
            }
            long overshootMillis = (System.nanoTime() - before) / 1_000_000L - SLEEP_MILLIS;
            long gcMillis = totalGcMillis();
            long gcDelta = gcMillis - lastGcMillis;
            lastGcMillis = gcMillis;

            int threshold = DisconnectumConfig.get().diagnostics().hiccupThresholdMillis();
            if (overshootMillis < threshold) {
                continue;
            }
            String cause = gcDelta * 2L >= overshootMillis
                    ? "garbage collection"
                    : "system (memory swapping, CPU starvation or JVM safepoint)";
            hiccupCount.increment();
            lastHiccupMillis = overshootMillis;
            lastCause = cause;
            worstHiccupMillis = Math.max(worstHiccupMillis, overshootMillis);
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

    private static long totalGcMillis() {
        long total = 0L;
        for (GarbageCollectorMXBean bean : ManagementFactory.getGarbageCollectorMXBeans()) {
            long time = bean.getCollectionTime();
            if (time > 0L) {
                total += time;
            }
        }
        return total;
    }
}
