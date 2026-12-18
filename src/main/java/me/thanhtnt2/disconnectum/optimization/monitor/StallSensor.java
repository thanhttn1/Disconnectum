package me.thanhtnt2.disconnectum.optimization.monitor;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.LongConsumer;

import me.thanhtnt2.disconnectum.optimization.Disconnectum;
import me.thanhtnt2.disconnectum.optimization.config.DisconnectumConfig;
import net.minecraft.server.MinecraftServer;

public final class StallSensor {

    private static final long STOP_JOIN_MILLIS = 200L;
    private static final long STALL_COUNT_THRESHOLD_MILLIS = 3000L;

    private final AtomicBoolean pausedSinceLastTick = new AtomicBoolean();
    private final LongAdder stallEvents = new LongAdder();
    private final AtomicLong worstStallMillis = new AtomicLong();

    private volatile MinecraftServer server;
    private volatile Thread serverThread;
    private volatile long lastProgressNanos;
    private volatile long currentStallMillis;
    private volatile boolean countedCurrentStall;
    private volatile boolean running;
    private volatile Thread activeThread;
    private volatile LongConsumer stallHeartbeatCallback = stallMillis -> {};

    public void setStallHeartbeatCallback(LongConsumer callback) {
        this.stallHeartbeatCallback = callback != null ? callback : stallMillis -> {};
    }

    public synchronized void start(MinecraftServer targetServer) {
        this.server = targetServer;
        this.serverThread = targetServer != null ? targetServer.getRunningThread() : Thread.currentThread();
        this.lastProgressNanos = System.nanoTime();
        this.currentStallMillis = 0L;
        this.countedCurrentStall = false;
        this.pausedSinceLastTick.set(false);
        if (running) {
            return;
        }
        running = true;
        Thread worker = new Thread(this::pollLoop, "Disconnectum-StallSensor");
        worker.setDaemon(true);
        activeThread = worker;
        worker.start();
    }

    public synchronized void stop() {
        running = false;
        Thread worker = activeThread;
        activeThread = null;
        server = null;
        serverThread = null;
        currentStallMillis = 0L;
        countedCurrentStall = false;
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
        stallEvents.reset();
        worstStallMillis.set(0L);
        currentStallMillis = 0L;
        countedCurrentStall = false;
        pausedSinceLastTick.set(false);
        lastProgressNanos = 0L;
    }

    public void markProgress(long nowNanos) {
        lastProgressNanos = nowNanos;
        currentStallMillis = 0L;
        countedCurrentStall = false;
    }

    public boolean consumePausedSinceLastTick() {
        return pausedSinceLastTick.getAndSet(false);
    }

    public boolean isRunning() {
        return running;
    }

    public long currentStallMillis() {
        return currentStallMillis;
    }

    public boolean isStalling() {
        return currentStallMillis >= STALL_COUNT_THRESHOLD_MILLIS;
    }

    public long stallEvents() {
        return stallEvents.sum();
    }

    public long worstStallMillis() {
        return worstStallMillis.get();
    }

    public Thread serverThread() {
        return serverThread;
    }

    private void pollLoop() {
        Thread self = Thread.currentThread();
        while (running && activeThread == self && !self.isInterrupted()) {
            DisconnectumConfig.Snapshot settings = DisconnectumConfig.get();
            long interval = Math.clamp(settings.diagnostics().stallSensorIntervalMillis(), 50, 2000);
            try {
                Thread.sleep(interval);
            } catch (InterruptedException interrupted) {
                return;
            }
            if (!running || activeThread != self) {
                return;
            }
            if (!settings.enabled()) {
                currentStallMillis = 0L;
                continue;
            }
            MinecraftServer srv = server;
            if (srv == null) {
                continue;
            }
            // singleplayer ESC pause skips ServerTickEvent; sample isPaused() off-tick so resume gap isn't counted as lag
            if (srv.isPaused()) {
                pausedSinceLastTick.set(true);
                lastProgressNanos = System.nanoTime();
                currentStallMillis = 0L;
                countedCurrentStall = false;
                ServerLoadMonitor.INSTANCE.markPaused(true);
                continue;
            }
            ServerLoadMonitor.INSTANCE.markPaused(false);
            long last = lastProgressNanos;
            if (last == 0L) {
                continue;
            }
            long nowNanos = System.nanoTime();
            long elapsedMs = Math.max(0L, (nowNanos - last) / 1_000_000L);
            currentStallMillis = elapsedMs;
            ServerLoadMonitor.INSTANCE.updateExternalStall(elapsedMs, nowNanos);

            if (elapsedMs >= STALL_COUNT_THRESHOLD_MILLIS) {
                worstStallMillis.accumulateAndGet(elapsedMs, Math::max);
                if (!countedCurrentStall) {
                    countedCurrentStall = true;
                    stallEvents.increment();
                }
            }

            DisconnectumConfig.KeepAlive ka = settings.keepAlive();
            if (ka.offTickHeartbeat() && elapsedMs >= ka.heartbeatTriggerMillis()) {
                try {
                    stallHeartbeatCallback.accept(elapsedMs);
                } catch (RuntimeException exception) {
                    Disconnectum.LOGGER.debug("Off-tick stall heartbeat callback failed", exception);
                }
            }
        }
    }
}
