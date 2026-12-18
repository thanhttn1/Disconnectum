package me.thanhtnt2.disconnectum.optimization.network;

import java.util.function.BooleanSupplier;

import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import net.minecraft.network.Connection;
import net.minecraft.network.ConnectionProtocol;
import net.minecraft.network.PacketEncoder;
import net.minecraft.network.PacketListener;
import net.minecraft.network.protocol.common.ClientboundKeepAlivePacket;
import net.minecraft.network.protocol.common.ServerboundKeepAlivePacket;

public final class FastKeepAliveHandler extends ChannelInboundHandlerAdapter {

    public static final String HANDLER_NAME = "disconnectum_fast_keepalive";

    private final Connection connection;
    private final BooleanSupplier enabledSupplier;

    public FastKeepAliveHandler(Connection connection, BooleanSupplier enabledSupplier) {
        this.connection = connection;
        this.enabledSupplier = enabledSupplier != null ? enabledSupplier : () -> true;
    }

    @Override
    public void channelRead(ChannelHandlerContext context, Object message) {
        if (message instanceof ClientboundKeepAlivePacket keepAlive
                && enabledSupplier.getAsBoolean()
                && canSafelyReply(context, keepAlive)) {
            connection.send(new ServerboundKeepAlivePacket(keepAlive.getId()));
            KeepAliveStats.recordFastReply();
            // suppress forwarding so ClientCommonPacketListenerImpl does not queue/send a duplicate reply (server kicks on dupes)
            return;
        }
        context.fireChannelRead(message);
    }

    private boolean canSafelyReply(ChannelHandlerContext context, ClientboundKeepAlivePacket keepAlive) {
        if (connection == null || !connection.isConnected()) {
            return false;
        }
        PacketListener listener = connection.getPacketListener();
        if (listener == null || !listener.shouldHandleMessage(keepAlive)) {
            return false;
        }
        ConnectionProtocol inProto = listener.protocol();
        if (inProto != ConnectionProtocol.PLAY && inProto != ConnectionProtocol.CONFIGURATION) {
            return false;
        }
        // check outbound encoder on event loop so play<->config unconfigured swaps never throw EncoderException
        ChannelHandler encoder = context.pipeline().get("encoder");
        if (!(encoder instanceof PacketEncoder<?> packetEncoder)) {
            return false;
        }
        ConnectionProtocol outProto = packetEncoder.getProtocolInfo().id();
        return outProto == inProto;
    }
}
