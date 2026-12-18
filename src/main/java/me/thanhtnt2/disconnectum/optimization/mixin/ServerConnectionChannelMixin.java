package me.thanhtnt2.disconnectum.optimization.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import io.netty.channel.Channel;
import me.thanhtnt2.disconnectum.optimization.config.DisconnectumConfig;
import me.thanhtnt2.disconnectum.optimization.network.NettyTimeoutUtil;

@Mixin(targets = "net.minecraft.server.network.ServerConnectionListener$1", priority = 1100)
public abstract class ServerConnectionChannelMixin {

    @Inject(method = "initChannel(Lio/netty/channel/Channel;)V", at = @At("TAIL"))
    private void disconnectum$raiseServerReadTimeout(Channel channel, CallbackInfo ci) {
        DisconnectumConfig.Snapshot settings = DisconnectumConfig.get();
        if (!settings.enabled()) {
            return;
        }
        NettyTimeoutUtil.raiseReadTimeoutIfHigher(channel, settings.keepAlive().serverReadTimeoutSeconds());
    }
}
