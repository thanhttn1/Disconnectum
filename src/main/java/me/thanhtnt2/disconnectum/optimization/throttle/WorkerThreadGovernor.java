package me.thanhtnt2.disconnectum.optimization.throttle;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

import me.thanhtnt2.disconnectum.optimization.Disconnectum;
import me.thanhtnt2.disconnectum.optimization.config.DisconnectumConfig;

/**
 * Lowers the priority of background worker threads so the server thread and the render thread are
 * scheduled first when the CPU is saturated, and puts every change back when the feature is switched off.
 *
 * <p>Minecraft's shared pool ("Worker-Main-N") is a {@link java.util.concurrent.ForkJoinPool} that creates and
 * retires threads at will, so a one-off change would not last. Instead the thread list is swept periodically.
 * The sweep uses {@link ThreadGroup#enumerate}, which does not pause the JVM, unlike
 * {@link Thread#getAllStackTraces()}.
 *
 * <p>Every change is remembered together with the thread's original priority. {@link #restoreAll()} only
 * touches a thread whose priority is still the value we set, so a priority that another mod chose in the
 * meantime is never overwritten. The map holds threads weakly and cannot keep a dead thread alive.
 *
 * <p>Server thread only; the class is not thread safe by design.
 */
public final class WorkerThreadGovernor {

    private record Change(int original, int applied) {
    }

    private final Map<Thread, Change> changes = new WeakHashMap<>();
    private boolean loggedFirstChange;

    /**
     * Applies the configured priority to every matching thread, or restores all of them when the feature is off.
     *
     * @param active {@code false} while the whole mod is switched off
     * @return how many threads had their priority lowered by this sweep
     */
    public int sweep(DisconnectumConfig.Threads config, boolean active) {
        if (!active || !config.enabled() || config.namePrefixes().isEmpty()) {
            restoreAll();
            return 0;
        }
        int target = Math.clamp(config.workerPriority(), Thread.MIN_PRIORITY, Thread.MAX_PRIORITY);
        int lowered = 0;
        for (Thread thread : snapshotThreads()) {
            if (thread == null || !thread.isAlive() || !matches(thread.getName(), config.namePrefixes())) {
                continue;
            }
            if (apply(thread, target)) {
                lowered++;
            }
        }
        if (lowered > 0 && !loggedFirstChange) {
            loggedFirstChange = true;
            Disconnectum.LOGGER.info("Lowered {} background thread(s) to priority {}", lowered, target);
        }
        return lowered;
    }

    /** Puts every thread we touched back to its original priority, unless someone else changed it since. */
    public void restoreAll() {
        if (changes.isEmpty()) {
            return;
        }
        for (Map.Entry<Thread, Change> entry : new ArrayList<>(changes.entrySet())) {
            Thread thread = entry.getKey();
            Change change = entry.getValue();
            if (thread != null && thread.isAlive() && thread.getPriority() == change.applied()) {
                thread.setPriority(change.original());
            }
        }
        changes.clear();
    }

    /** Number of live threads currently held at a lowered priority. */
    public int loweredThreadCount() {
        return changes.size();
    }

    private boolean apply(Thread thread, int target) {
        Change known = changes.get(thread);
        int current = thread.getPriority();
        if (known == null) {
            if (current <= target) {
                return false;
            }
            changes.put(thread, new Change(current, target));
            thread.setPriority(target);
            return true;
        }
        if (current == known.applied() && current != target) {
            // The configured priority changed while the thread was already lowered.
            changes.put(thread, new Change(known.original(), target));
            thread.setPriority(target);
        }
        return false;
    }

    private static boolean matches(String threadName, List<String> prefixes) {
        for (String prefix : prefixes) {
            if (threadName.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    private static Thread[] snapshotThreads() {
        ThreadGroup root = Thread.currentThread().getThreadGroup();
        while (root.getParent() != null) {
            root = root.getParent();
        }
        // enumerate() silently truncates, so retry with a bigger buffer until everything fits.
        Thread[] buffer = new Thread[root.activeCount() + 32];
        int count = root.enumerate(buffer, true);
        while (count == buffer.length) {
            buffer = new Thread[buffer.length * 2];
            count = root.enumerate(buffer, true);
        }
        return buffer;
    }
}
