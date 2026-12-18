package me.thanhtnt2.disconnectum.optimization.network;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import io.netty.channel.Channel;
import io.netty.channel.ChannelHandler;
import me.thanhtnt2.disconnectum.optimization.Disconnectum;
import me.thanhtnt2.disconnectum.optimization.config.DisconnectumConfig;
import net.minecraft.Util;
import net.minecraft.network.Connection;
import net.minecraft.network.ConnectionProtocol;
import net.minecraft.network.PacketEncoder;
import net.minecraft.network.protocol.common.ClientboundKeepAlivePacket;
import net.minecraft.network.protocol.common.ClientboundPingPacket;
import net.minecraft.server.network.ServerCommonPacketListenerImpl;
import net.minecraft.server.network.ServerConfigurationPacketListenerImpl;
import net.minecraft.server.network.ServerGamePacketListenerImpl;

public final class StallHeartbeatService {

    // non-zero magic id; cfg phase triggers runConfiguration() on pong id 0 so ping is play-only anyway
    public static final int HEARTBEAT_PING_ID = 0x4449_5343;
    private static final long DEAD_PEER_SILENCE_BUFFER_MILLIS = 15_000L;

    public interface ManagedListener {
        KeepAliveChallengeRing disconnectum$challengeRing();

        boolean disconnectum$isListenerClosed();

        boolean disconnectum$isSingleplayerOwnerSafe();

        Connection disconnectum$connection();
    }

    // keyed by Connection so config<->play listener swaps overwrite instead of leaking old listeners
    private static final ConcurrentHashMap<Connection, ServerCommonPacketListenerImpl> ACTIVE = new ConcurrentHashMap<>();

    private StallHeartbeatService() {
    }

    public static void register(Connection connection, ServerCommonPacketListenerImpl listener) {
        if (connection == null || listener == null || connection.isMemoryConnection()) {
            return;
        }
        ACTIVE.put(connection, listener);
    }

    public static void unregister(Connection connection, ServerCommonPacketListenerImpl listener) {
        if (connection == null || listener == null) {
            return;
        }
        ACTIVE.remove(connection, listener);
    }

    public static void clearAll() {
        ACTIVE.clear();
    }

    public static int activeConnectionCount() {
        return ACTIVE.size();
    }

    public static void onStallDetected(long elapsedStallMillis) {
        DisconnectumConfig.Snapshot settings = DisconnectumConfig.get();
        if (!settings.enabled()) {
            return;
        }
        DisconnectumConfig.KeepAlive ka = settings.keepAlive();
        if (!ka.offTickHeartbeat()) {
            return;
        }
        long maxGraceMillis = ka.maxStallGraceSeconds() * 1000L;
        if (elapsedStallMillis < ka.heartbeatTriggerMillis() || elapsedStallMillis > maxGraceMillis) {
            return;
        }
        if (ACTIVE.isEmpty()) {
            return;
        }
        long intervalMillis = ka.heartbeatIntervalMillis();
        long nowMillis = Util.getMillis();

        for (Map.Entry<Connection, ServerCommonPacketListenerImpl> entry : ACTIVE.entrySet()) {
            Connection connection = entry.getKey();
            ServerCommonPacketListenerImpl listener = entry.getValue();
            if (!connection.isConnected() || connection.isMemoryConnection()) {
                ACTIVE.remove(connection, listener);
                continue;
            }
            if (connection.getPacketListener() != listener || !(listener instanceof ManagedListener managed)) {
                continue;
            }
            if (managed.disconnectum$isListenerClosed() || managed.disconnectum$isSingleplayerOwnerSafe()) {
                continue;
            }
            KeepAliveChallengeRing ring = managed.disconnectum$challengeRing();
            if (nowMillis - ring.lastInboundMillis() >= maxGraceMillis + DEAD_PEER_SILENCE_BUFFER_MILLIS) {
                continue;
            }
            if (!ring.isHeartbeatDue(nowMillis, intervalMillis)) {
                continue;
            }
            Channel channel = connection.channel();
            if (channel == null || !channel.isActive()) {
                continue;
            }
            // dispatch onto channel event loop so pipeline encoder check + send serialize with protocol swaps
            channel.eventLoop().execute(() -> sendOnEventLoop(connection, listener, managed, ring, channel, intervalMillis));
        }
    }

    private static void sendOnEventLoop(Connection connection, ServerCommonPacketListenerImpl listener,
                                        ManagedListener managed, KeepAliveChallengeRing ring,
                                        Channel channel, long intervalMillis) {
        try {
            if (!channel.isActive() || !connection.isConnected()
                    || connection.getPacketListener() != listener
                    || managed.disconnectum$isListenerClosed()
                    || managed.disconnectum$isSingleplayerOwnerSafe()) {
                return;
            }
            ChannelHandler encoder = channel.pipeline().get("encoder");
            if (!(encoder instanceof PacketEncoder<?> packetEncoder)) {
                return;
            }
            ConnectionProtocol outProto = packetEncoder.getProtocolInfo().id();
            long nowMillis = Util.getMillis();

            if (listener instanceof ServerGamePacketListenerImpl game && outProto == ConnectionProtocol.PLAY) {
                if (!game.isAcceptingMessages()) {
                    return;
                }
                if (!ring.tryMarkHeartbeatSent(nowMillis, intervalMillis)) {
                    return;
                }
                connection.send(new ClientboundPingPacket(HEARTBEAT_PING_ID));
                KeepAliveStats.recordHeartbeatSent();
            } else if (listener instanceof ServerConfigurationPacketListenerImpl cfg
                    && outProto == ConnectionProtocol.CONFIGURATION) {
                if (!cfg.isAcceptingMessages()) {
                    return;
                }
                if (!ring.tryMarkHeartbeatSent(nowMillis, intervalMillis)) {
                    return;
                }
                // cfg phase must not use ping id 0 (triggers runConfiguration); ring-buffered keep-alive is safe
                long challengeId = ring.allocateHeartbeatChallenge(nowMillis);
                connection.send(new ClientboundKeepAlivePacket(challengeId));
                KeepAliveStats.recordHeartbeatSent();
            }
        } catch (RuntimeException exception) {
            Disconnectum.LOGGER.debug("Skipped stall heartbeat on {}", channel.remoteAddress(), exception);
        }
    }
}
