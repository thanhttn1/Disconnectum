package me.thanhtnt2.disconnectum.optimization.mixin;

import me.thanhtnt2.disconnectum.optimization.network.KeepAliveGuard;
import net.minecraft.Util;
import net.minecraft.server.network.ServerCommonPacketListenerImpl;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Postpones vanilla's keep-alive timeout when it is caused by lag instead of a dead connection.
 *
 * <p>The method is called {@code keepConnectionAlive} in the 1.21.1 Mojang mappings. This is deliberately a
 * single {@code HEAD} inject that only adjusts a timestamp: it never cancels, redirects or overwrites anything,
 * so it stacks with other mods touching the same method. The decision lives in {@link KeepAliveGuard}; this
 * class is only the hook. The class also exists in the client jar because the integrated server lives there,
 * which is why the mixin must not be restricted to a dedicated server.
 */
@Mixin(ServerCommonPacketListenerImpl.class)
public abstract class ServerKeepAliveMixin {

    @Shadow
    private long keepAliveTime;

    @Shadow
    private boolean keepAlivePending;

    @Shadow
    protected abstract boolean isSingleplayerOwner();

    @Inject(method = "keepConnectionAlive", at = @At("HEAD"))
    private void disconnectum$postponeLagTimeout(CallbackInfo callbackInfo) {
        KeepAliveGuard.recordHookCall();
        if (!keepAlivePending) {
            return;
        }
        long now = Util.getMillis();
        long millisSinceKeepAlive = now - keepAliveTime;
        if (millisSinceKeepAlive < KeepAliveGuard.VANILLA_TIMEOUT_MILLIS) {
            return;
        }
        if (KeepAliveGuard.shouldForgiveTimeout(isSingleplayerOwner(), millisSinceKeepAlive)) {
            // Moving the timestamp makes vanilla's own check pass; the pending reply is still honoured later.
            keepAliveTime = now;
        }
    }
}
