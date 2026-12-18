package me.thanhtnt2.disconnectum.optimization.network;

import java.util.NoSuchElementException;
import java.util.function.BooleanSupplier;

import io.netty.channel.Channel;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelPipeline;
import io.netty.channel.local.LocalChannel;
import io.netty.channel.local.LocalServerChannel;
import io.netty.handler.timeout.IdleStateHandler;
import io.netty.handler.timeout.ReadTimeoutHandler;
import me.thanhtnt2.disconnectum.optimization.Disconnectum;
import net.minecraft.network.Connection;

public final class NettyTimeoutUtil {

    public static final String TIMEOUT_HANDLER_NAME = "timeout";
    public static final String PACKET_HANDLER_NAME = "packet_handler";

    private NettyTimeoutUtil() {
    }

    public static boolean isLocalChannel(Channel channel) {
        return channel instanceof LocalChannel || channel instanceof LocalServerChannel;
    }

    public static void raiseReadTimeoutIfHigher(Channel channel, int configuredSeconds) {
        if (channel == null || configuredSeconds <= 0 || isLocalChannel(channel)) {
            return;
        }
        if (channel.eventLoop().inEventLoop()) {
            applyReadTimeoutOnEventLoop(channel, configuredSeconds);
        } else {
            channel.eventLoop().execute(() -> applyReadTimeoutOnEventLoop(channel, configuredSeconds));
        }
    }

    public static void syncFastKeepAlive(Channel channel, Connection connection,
                                         boolean install, BooleanSupplier enabledCheck) {
        if (channel == null || connection == null || isLocalChannel(channel)) {
            return;
        }
        if (channel.eventLoop().inEventLoop()) {
            applyFastKeepAliveOnEventLoop(channel, connection, install, enabledCheck);
        } else {
            channel.eventLoop().execute(() -> applyFastKeepAliveOnEventLoop(channel, connection, install, enabledCheck));
        }
    }

    static boolean applyReadTimeoutOnEventLoop(Channel channel, int configuredSeconds) {
        if (!channel.isOpen() || configuredSeconds <= 0 || isLocalChannel(channel)) {
            return false;
        }
        ChannelPipeline pipeline = channel.pipeline();
        ChannelHandler existing = pipeline.get(TIMEOUT_HANDLER_NAME);
        if (existing == null) {
            return false;
        }
        long existingSeconds = readTimeoutSeconds(existing);
        if (!shouldRaiseTimeout(existingSeconds, configuredSeconds)) {
            return false;
        }
        try {
            pipeline.replace(TIMEOUT_HANDLER_NAME, TIMEOUT_HANDLER_NAME, new ReadTimeoutHandler(configuredSeconds));
            KeepAliveStats.recordReadTimeoutAdjusted();
            Disconnectum.LOGGER.debug("Raised Netty read timeout on {} from {}s to {}s",
                    channel.remoteAddress(), existingSeconds, configuredSeconds);
            return true;
        } catch (NoSuchElementException | IllegalArgumentException ignored) {
            return false;
        }
    }

    static boolean shouldRaiseTimeout(long existingSeconds, int configuredSeconds) {
        return configuredSeconds > 0 && configuredSeconds > existingSeconds;
    }

    static long readTimeoutSeconds(ChannelHandler handler) {
        if (handler instanceof IdleStateHandler idle) {
            return readerIdleMillisToSeconds(idle.getReaderIdleTimeInMillis());
        }
        // unknown custom handler under "timeout"; leave untouched rather than clobbering
        return Long.MAX_VALUE;
    }

    static long readerIdleMillisToSeconds(long readerIdleMillis) {
        // <= 0 disables Netty reader idle timeout (infinite); never downgrade to a finite value
        return readerIdleMillis <= 0L ? Long.MAX_VALUE : (readerIdleMillis + 999L) / 1000L;
    }

    private static void applyFastKeepAliveOnEventLoop(Channel channel, Connection connection,
                                                      boolean install, BooleanSupplier enabledCheck) {
        if (!channel.isOpen()) {
            return;
        }
        ChannelPipeline pipeline = channel.pipeline();
        ChannelHandler existing = pipeline.get(FastKeepAliveHandler.HANDLER_NAME);
        if (!install) {
            if (existing != null) {
                try {
                    pipeline.remove(FastKeepAliveHandler.HANDLER_NAME);
                } catch (NoSuchElementException ignored) {
                }
            }
            return;
        }
        if (existing != null) {
            return;
        }
        FastKeepAliveHandler handler = new FastKeepAliveHandler(connection, enabledCheck);
        try {
            if (pipeline.get(PACKET_HANDLER_NAME) != null) {
                pipeline.addBefore(PACKET_HANDLER_NAME, FastKeepAliveHandler.HANDLER_NAME, handler);
            } else {
                pipeline.addLast(FastKeepAliveHandler.HANDLER_NAME, handler);
            }
        } catch (NoSuchElementException | IllegalArgumentException ignored) {
        }
    }
}
