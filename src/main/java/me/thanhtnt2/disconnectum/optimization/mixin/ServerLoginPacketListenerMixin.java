package me.thanhtnt2.disconnectum.optimization.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import me.thanhtnt2.disconnectum.optimization.config.DisconnectumConfig;
import me.thanhtnt2.disconnectum.optimization.network.KeepAliveStats;
import net.minecraft.server.network.ServerLoginPacketListenerImpl;

@Mixin(ServerLoginPacketListenerImpl.class)
public abstract class ServerLoginPacketListenerMixin {

    @Unique
    private static final int VANILLA_MAX_LOGIN_TICKS = 600;

    @Shadow
    private int tick;

    @Unique
    private int disconnectum$elapsedTicks;

    @Unique
    private boolean disconnectum$extensionRecorded;

    @Inject(method = "tick", at = @At("HEAD"))
    private void disconnectum$countLoginTick(CallbackInfo ci) {
        this.disconnectum$elapsedTicks++;
    }

    // hook at disconnect so mods raising vanilla's 600-tick constant (e.g. PacketFixer 120s) stay exact max(existing, configured)
    @Inject(
            method = "tick",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/server/network/ServerLoginPacketListenerImpl;disconnect(Lnet/minecraft/network/chat/Component;)V"
            ),
            cancellable = true
    )
    private void disconnectum$extendSlowLogin(CallbackInfo ci) {
        DisconnectumConfig.Snapshot settings = DisconnectumConfig.get();
        if (!settings.enabled()) {
            return;
        }
        int targetTicks = Math.max(VANILLA_MAX_LOGIN_TICKS, settings.keepAlive().loginTimeoutSeconds() * 20);
        if (this.disconnectum$elapsedTicks <= targetTicks) {
            this.tick--;
            if (!this.disconnectum$extensionRecorded) {
                this.disconnectum$extensionRecorded = true;
                KeepAliveStats.recordLoginExtension();
            }
            ci.cancel();
        }
    }
}
