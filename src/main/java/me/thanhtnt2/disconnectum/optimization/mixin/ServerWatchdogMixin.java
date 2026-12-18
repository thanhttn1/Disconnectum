package me.thanhtnt2.disconnectum.optimization.mixin;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import me.thanhtnt2.disconnectum.optimization.compat.CompatRegistry;
import me.thanhtnt2.disconnectum.optimization.config.DisconnectumConfig;
import me.thanhtnt2.disconnectum.optimization.monitor.WatchdogGuard;
import net.minecraft.Util;
import net.minecraft.server.dedicated.DedicatedServer;
import net.minecraft.server.dedicated.ServerWatchdog;
import net.minecraft.util.TimeUtil;

@Mixin(ServerWatchdog.class)
public abstract class ServerWatchdogMixin {

    @Shadow
    @Final
    private DedicatedServer server;

    @Shadow
    @Final
    private long maxTickTimeNanos;

    // sleep in ~1s grace steps before vanilla reads nextTickTime/nanos so real deadlocks & cap fall through to vanilla crash
    @Inject(
            method = "run",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/server/dedicated/DedicatedServer;getNextTickTime()J"
            ),
            cancellable = true
    )
    private void disconnectum$applyWatchdogGrace(CallbackInfo ci) {
        if (this.maxTickTimeNanos <= 0L) {
            return;
        }
        long marginNanos = Math.min(50_000_000L, this.maxTickTimeNanos / 4L);
        while (this.server.isRunning()) {
            long elapsedNanos = Util.getNanos() - this.server.getNextTickTime();
            if (elapsedNanos <= this.maxTickTimeNanos - marginNanos) {
                return;
            }
            if (elapsedNanos <= this.maxTickTimeNanos) {
                DisconnectumConfig.Snapshot settings = DisconnectumConfig.get();
                DisconnectumConfig.Watchdog wd = settings.watchdog();
                if (!settings.enabled() || !wd.enabled() || wd.graceSeconds() <= 0
                        || (wd.deferToTt20() && CompatRegistry.isTt20Loaded())) {
                    return;
                }
                long waitMs = Math.max(1L,
                        (this.maxTickTimeNanos - elapsedNanos) / TimeUtil.NANOSECONDS_PER_MILLISECOND + 2L);
                try {
                    Thread.sleep(waitMs);
                } catch (InterruptedException ignored) {
                }
                continue;
            }
            long effectiveMax = WatchdogGuard.effectiveMaxTickNanos(
                    this.server.getRunningThread(), elapsedNanos, this.maxTickTimeNanos);
            if (effectiveMax <= elapsedNanos) {
                return;
            }
            long sleepMs = Math.max(50L, Math.min(1_000L,
                    (effectiveMax - elapsedNanos) / TimeUtil.NANOSECONDS_PER_MILLISECOND));
            try {
                Thread.sleep(sleepMs);
            } catch (InterruptedException ignored) {
            }
        }
        // server stopped cleanly during grace loop; exit watchdog without triggering a spurious crash report
        if (!this.server.isRunning()) {
            ci.cancel();
        }
    }
}
