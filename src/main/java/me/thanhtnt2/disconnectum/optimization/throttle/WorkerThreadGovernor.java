package me.thanhtnt2.disconnectum.optimization.throttle;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.function.BooleanSupplier;
import java.util.function.IntSupplier;

import me.thanhtnt2.disconnectum.optimization.Disconnectum;
import me.thanhtnt2.disconnectum.optimization.compat.CompatRegistry;
import me.thanhtnt2.disconnectum.optimization.config.DisconnectumConfig;

public final class WorkerThreadGovernor {

    private static final String MAIN_WORKER_PREFIX = "Worker-Main-";

    private record Change(int original, int applied) {
    }

    private final BooleanSupplier threadTweakLoaded;
    private final IntSupplier serverThreadPriority;
    private final Map<Thread, Change> changes = new WeakHashMap<>();

    private boolean loggedFirstChange;
    private boolean loggedThreadTweakDeferral;
    private volatile boolean deferredToThreadTweak;
    private volatile int lastEffectivePriority = Thread.NORM_PRIORITY;

    public WorkerThreadGovernor() {
        this(CompatRegistry::isThreadTweakLoaded, () -> Thread.currentThread().getPriority());
    }

    WorkerThreadGovernor(BooleanSupplier threadTweakLoaded, IntSupplier serverThreadPriority) {
        this.threadTweakLoaded = threadTweakLoaded;
        this.serverThreadPriority = serverThreadPriority;
    }

    public int sweep(DisconnectumConfig.Threads config, boolean active) {
        return sweep(config, active, false);
    }

    public int sweep(DisconnectumConfig.Threads config, boolean active, boolean serverOverloaded) {
        return sweep(active && config.enabled(), config.workerPriority(), config.namePrefixes(),
                config.lowerMainWorkersOnlyWhileOverloaded(), config.overrideThreadMods(), serverOverloaded);
    }

    public synchronized int sweep(boolean active, int requestedPriority, List<String> configuredPrefixes,
                                  boolean lowerMainWorkersOnlyWhileOverloaded, boolean overrideThreadMods,
                                  boolean serverOverloaded) {
        pruneDeadThreads();
        if (!active) {
            restoreAll();
            deferredToThreadTweak = false;
            return 0;
        }

        List<String> effectivePrefixes = resolveEffectivePrefixes(
                configuredPrefixes, lowerMainWorkersOnlyWhileOverloaded, overrideThreadMods, serverOverloaded);

        if (effectivePrefixes.isEmpty()) {
            restoreAll();
            return 0;
        }

        // stay strictly below server thread priority (ModernFix sets IntegratedServer to 4)
        int serverPrio = Math.clamp(serverThreadPriority.getAsInt(), Thread.MIN_PRIORITY, Thread.MAX_PRIORITY);
        int ceiling = Math.max(Thread.MIN_PRIORITY, serverPrio - 1);
        int target = Math.clamp(requestedPriority, Thread.MIN_PRIORITY, ceiling);
        lastEffectivePriority = target;

        restoreNonMatching(effectivePrefixes);

        int lowered = 0;
        for (Thread thread : snapshotThreads()) {
            if (thread == null || !thread.isAlive() || !matches(thread.getName(), effectivePrefixes)) {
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

    public synchronized void restoreAll() {
        if (changes.isEmpty()) {
            return;
        }
        for (Map.Entry<Thread, Change> entry : new ArrayList<>(changes.entrySet())) {
            restoreThread(entry.getKey(), entry.getValue());
        }
        changes.clear();
    }

    public synchronized int loweredThreadCount() {
        pruneDeadThreads();
        return changes.size();
    }

    public boolean isDeferredToThreadTweak() {
        return deferredToThreadTweak;
    }

    public int lastEffectivePriority() {
        return lastEffectivePriority;
    }

    private List<String> resolveEffectivePrefixes(List<String> configuredPrefixes,
                                                  boolean lowerMainWorkersOnlyWhileOverloaded,
                                                  boolean overrideThreadMods,
                                                  boolean serverOverloaded) {
        boolean deferMain = threadTweakLoaded.getAsBoolean() && !overrideThreadMods;
        List<String> result = new ArrayList<>(configuredPrefixes.size() + 1);
        boolean sawMainPrefix = false;
        boolean skippedMainForThreadTweak = false;

        for (String prefix : configuredPrefixes) {
            if (prefix == null || prefix.isBlank()) {
                continue;
            }
            if (isMainWorkerPrefix(prefix)) {
                sawMainPrefix = true;
                if (deferMain) {
                    skippedMainForThreadTweak = true;
                    continue;
                }
            }
            result.add(prefix);
        }

        if (lowerMainWorkersOnlyWhileOverloaded && !sawMainPrefix) {
            if (deferMain) {
                skippedMainForThreadTweak = true;
            } else if (serverOverloaded) {
                result.add(MAIN_WORKER_PREFIX);
            }
        }

        deferredToThreadTweak = skippedMainForThreadTweak;
        if (skippedMainForThreadTweak && !loggedThreadTweakDeferral) {
            loggedThreadTweakDeferral = true;
            Disconnectum.LOGGER.info("ThreadTweak detected; deferring {} priority management to it", MAIN_WORKER_PREFIX);
        }
        return result;
    }

    private void restoreNonMatching(List<String> activePrefixes) {
        Iterator<Map.Entry<Thread, Change>> iterator = changes.entrySet().iterator();
        while (iterator.hasNext()) {
            Map.Entry<Thread, Change> entry = iterator.next();
            Thread thread = entry.getKey();
            if (thread == null || !thread.isAlive()) {
                iterator.remove();
                continue;
            }
            if (!matches(thread.getName(), activePrefixes)) {
                restoreThread(thread, entry.getValue());
                iterator.remove();
            }
        }
    }

    private void pruneDeadThreads() {
        changes.entrySet().removeIf(entry -> entry.getKey() == null || !entry.getKey().isAlive());
    }

    private static void restoreThread(Thread thread, Change change) {
        if (thread != null && thread.isAlive() && thread.getPriority() == change.applied()) {
            thread.setPriority(change.original());
        }
    }

    private boolean apply(Thread thread, int target) {
        Change known = changes.get(thread);
        int current = thread.getPriority();
        if (known == null) {
            if (current <= target) {
                return false;
            }
            thread.setPriority(target);
            // ThreadGroup maxPriority or JVM limits can clamp setPriority; store the real applied value
            int actual = thread.getPriority();
            if (actual < current) {
                changes.put(thread, new Change(current, actual));
                return true;
            }
            return false;
        }
        int desired = Math.min(target, known.original());
        if (current == known.applied() && current != desired) {
            thread.setPriority(desired);
            int actual = thread.getPriority();
            if (actual == known.original()) {
                changes.remove(thread);
            } else {
                changes.put(thread, new Change(known.original(), actual));
            }
        }
        return false;
    }

    private static boolean isMainWorkerPrefix(String prefix) {
        return prefix.startsWith("Worker-Main") || MAIN_WORKER_PREFIX.startsWith(prefix);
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
        Thread[] buffer = new Thread[root.activeCount() + 32];
        int count = root.enumerate(buffer, true);
        while (count == buffer.length) {
            buffer = new Thread[buffer.length * 2];
            count = root.enumerate(buffer, true);
        }
        return buffer;
    }
}
