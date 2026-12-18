package me.thanhtnt2.disconnectum.optimization;

import org.slf4j.Logger;

import com.mojang.logging.LogUtils;

import me.thanhtnt2.disconnectum.optimization.api.DisconnectumApi;
import me.thanhtnt2.disconnectum.optimization.command.DisconnectumCommand;
import me.thanhtnt2.disconnectum.optimization.compat.CompatRegistry;
import me.thanhtnt2.disconnectum.optimization.compat.MineColoniesThrottle;
import me.thanhtnt2.disconnectum.optimization.config.DisconnectumConfig;
import me.thanhtnt2.disconnectum.optimization.monitor.HiccupMeter;
import me.thanhtnt2.disconnectum.optimization.monitor.ServerLoadEvents;
import me.thanhtnt2.disconnectum.optimization.monitor.ServerLoadMonitor;
import me.thanhtnt2.disconnectum.optimization.monitor.StallSensor;
import me.thanhtnt2.disconnectum.optimization.monitor.WatchdogGuard;
import me.thanhtnt2.disconnectum.optimization.network.StallHeartbeatService;
import me.thanhtnt2.disconnectum.optimization.throttle.ChunkyThrottle;
import me.thanhtnt2.disconnectum.optimization.throttle.WorkerThreadGovernor;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.fml.event.lifecycle.FMLCommonSetupEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.RegisterCommandsEvent;

@Mod(Disconnectum.MOD_ID)
public final class Disconnectum {

    public static final String MOD_ID = "disconnectum";
    public static final Logger LOGGER = LogUtils.getLogger();

    private static final String CHUNKY_MAX_WORKING_PROPERTY = "chunky.maxWorkingCount";

    private final ChunkyThrottle chunkyThrottle = new ChunkyThrottle();
    private final MineColoniesThrottle mineColoniesThrottle = new MineColoniesThrottle();
    private final WorkerThreadGovernor workerThreadGovernor = new WorkerThreadGovernor();
    private final HiccupMeter hiccupMeter = new HiccupMeter();
    private final StallSensor stallSensor = new StallSensor();

    @SuppressWarnings("deprecation")
    public Disconnectum(IEventBus modEventBus, ModContainer modContainer) {
        // client config is registered in DisconnectumClient to avoid duplicate CLIENT registration
        modContainer.registerConfig(ModConfig.Type.COMMON, DisconnectumConfig.SPEC);
        modEventBus.addListener(DisconnectumConfig::onConfigLoad);
        modEventBus.addListener(DisconnectumConfig::onConfigReload);
        modEventBus.addListener(this::onCommonSetup);

        WatchdogGuard.setTt20Detector(CompatRegistry::isTt20Loaded);
        stallSensor.setStallHeartbeatCallback(StallHeartbeatService::onStallDetected);

        DisconnectumApi.bindLoadView(ServerLoadMonitor.INSTANCE);
        DisconnectumApi.registerThrottle(ResourceLocation.fromNamespaceAndPath(MOD_ID, "chunky"), chunkyThrottle);
        DisconnectumApi.registerThrottle(ResourceLocation.fromNamespaceAndPath(MOD_ID, "minecolonies"), mineColoniesThrottle);

        NeoForge.EVENT_BUS.register(new ServerLoadEvents(
                chunkyThrottle, mineColoniesThrottle, workerThreadGovernor, hiccupMeter, stallSensor));
        NeoForge.EVENT_BUS.addListener(this::onRegisterCommands);
    }

    private void onCommonSetup(FMLCommonSetupEvent event) {
        applyChunkyConcurrencyCap();
    }

    private void onRegisterCommands(RegisterCommandsEvent event) {
        DisconnectumCommand.register(event.getDispatcher(),
                chunkyThrottle, mineColoniesThrottle, workerThreadGovernor, hiccupMeter, stallSensor);
    }

    private static void applyChunkyConcurrencyCap() {
        if (!CompatRegistry.isChunkyLoaded()) {
            return;
        }
        // launcher JVM arg always wins over config
        if (System.getProperty(CHUNKY_MAX_WORKING_PROPERTY) != null) {
            return;
        }
        DisconnectumConfig.Snapshot settings = DisconnectumConfig.get();
        int cap = settings.enabled() ? settings.chunky().maxWorkingCount() : 0;
        DisconnectumConfig.markChunkyCapApplied(cap);
        if (cap <= 0) {
            return;
        }
        System.setProperty(CHUNKY_MAX_WORKING_PROPERTY, Integer.toString(cap));
        LOGGER.info("Limited Chunky to {} simultaneous chunk requests", cap);
    }
}
