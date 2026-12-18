package me.thanhtnt2.disconnectum.optimization.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import io.netty.channel.Channel;
import me.thanhtnt2.disconnectum.optimization.config.DisconnectumClientConfig;
import me.thanhtnt2.disconnectum.optimization.config.DisconnectumConfig;
import me.thanhtnt2.disconnectum.optimization.network.NettyTimeoutUtil;
import net.minecraft.network.Connection;

@Mixin(targets = "net.minecraft.network.Connection$1", priority = 1100)
public abstract class ClientConnectionChannelMixin {

    @Inject(method = "initChannel(Lio/netty/channel/Channel;)V", at = @At("TAIL"))
    private void disconnectum$configureClientChannel(Channel channel, CallbackInfo ci) {
        DisconnectumConfig.Snapshot common = DisconnectumConfig.get();
        if (!common.enabled()) {
            return;
        }
        DisconnectumClientConfig.Snapshot client = DisconnectumClientConfig.get();
        NettyTimeoutUtil.raiseReadTimeoutIfHigher(channel, client.clientReadTimeoutSeconds());
        if (client.fastReplyOnRemote()
                && channel.pipeline().get(NettyTimeoutUtil.PACKET_HANDLER_NAME) instanceof Connection connection) {
            NettyTimeoutUtil.syncFastKeepAlive(channel, connection, true,
                    () -> DisconnectumConfig.get().enabled() && DisconnectumClientConfig.get().fastReplyOnRemote());
        }
    }
}
