package me.thanhtnt2.disconnectum.optimization.client;

import java.lang.ref.WeakReference;

import me.thanhtnt2.disconnectum.optimization.Disconnectum;
import me.thanhtnt2.disconnectum.optimization.config.DisconnectumClientConfig;
import me.thanhtnt2.disconnectum.optimization.config.DisconnectumConfig;
import me.thanhtnt2.disconnectum.optimization.network.NettyTimeoutUtil;
import net.minecraft.network.Connection;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.fml.event.config.ModConfigEvent;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.gui.ConfigurationScreen;
import net.neoforged.neoforge.client.gui.IConfigScreenFactory;

@Mod(value = Disconnectum.MOD_ID, dist = Dist.CLIENT)
@EventBusSubscriber(modid = Disconnectum.MOD_ID, value = Dist.CLIENT)
public final class DisconnectumClient {

    private static volatile WeakReference<Connection> activeRemoteConnection = new WeakReference<>(null);

    public DisconnectumClient(IEventBus modEventBus, ModContainer container) {
        container.registerConfig(ModConfig.Type.CLIENT, DisconnectumClientConfig.SPEC);
        modEventBus.addListener(DisconnectumClientConfig::onConfigLoad);
        // LOWEST ensures DisconnectumConfig.onConfigReload updates master enabled flag before we re-sync pipeline
        modEventBus.addListener(EventPriority.LOWEST, DisconnectumClient::onConfigReload);
        container.registerExtensionPoint(IConfigScreenFactory.class, ConfigurationScreen::new);
    }

    @SubscribeEvent
    static void onLoggingIn(ClientPlayerNetworkEvent.LoggingIn event) {
        Connection connection = event.getConnection();
        if (connection == null || NettyTimeoutUtil.isLocalChannel(connection.channel())) {
            return;
        }
        activeRemoteConnection = new WeakReference<>(connection);
        syncFastKeepAlive(connection);
    }

    @SubscribeEvent
    static void onLoggingOut(ClientPlayerNetworkEvent.LoggingOut event) {
        activeRemoteConnection = new WeakReference<>(null);
    }

    private static void onConfigReload(ModConfigEvent.Reloading event) {
        if (event.getConfig().getSpec() == DisconnectumClientConfig.SPEC) {
            DisconnectumClientConfig.onConfigReload(event);
        }
        Connection connection = activeRemoteConnection.get();
        if (connection != null) {
            syncFastKeepAlive(connection);
        }
    }

    private static void syncFastKeepAlive(Connection connection) {
        boolean install = isFastReplyEnabled();
        NettyTimeoutUtil.syncFastKeepAlive(connection.channel(), connection, install,
                DisconnectumClient::isFastReplyEnabled);
    }

    private static boolean isFastReplyEnabled() {
        return DisconnectumConfig.get().enabled() && DisconnectumClientConfig.get().fastReplyOnRemote();
    }
}
