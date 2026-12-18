package me.thanhtnt2.disconnectum.optimization.command;

import java.util.List;
import java.util.Locale;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;

import me.thanhtnt2.disconnectum.optimization.api.ServerLoadSnapshot;
import me.thanhtnt2.disconnectum.optimization.compat.MineColoniesThrottle;
import me.thanhtnt2.disconnectum.optimization.config.ChunkyMode;
import me.thanhtnt2.disconnectum.optimization.config.ConfigPreset;
import me.thanhtnt2.disconnectum.optimization.config.DisconnectumConfig;
import me.thanhtnt2.disconnectum.optimization.monitor.HiccupMeter;
import me.thanhtnt2.disconnectum.optimization.monitor.ServerLoadMonitor;
import me.thanhtnt2.disconnectum.optimization.monitor.StallSensor;
import me.thanhtnt2.disconnectum.optimization.throttle.ChunkyThrottle;
import me.thanhtnt2.disconnectum.optimization.throttle.WorkerThreadGovernor;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

public final class DisconnectumCommand {

    private DisconnectumCommand() {
    }

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher,
                                ChunkyThrottle chunkyThrottle,
                                MineColoniesThrottle mineColoniesThrottle,
                                WorkerThreadGovernor governor,
                                HiccupMeter hiccupMeter,
                                StallSensor stallSensor) {
        LiteralArgumentBuilder<CommandSourceStack> chunky = Commands.literal("chunky")
                .then(Commands.literal("continue").executes(ctx -> continueChunky(ctx, chunkyThrottle)))
                .then(Commands.literal("stop").executes(ctx -> stopChunky(ctx, chunkyThrottle)))
                .then(modeCommands());

        LiteralArgumentBuilder<CommandSourceStack> preset = Commands.literal("preset");
        for (ConfigPreset value : ConfigPreset.values()) {
            preset.then(Commands.literal(value.commandName()).executes(ctx -> applyPreset(ctx, value)));
        }

        dispatcher.register(Commands.literal("disconnectum")
                .requires(DisconnectumCommand::canUse)
                .then(Commands.literal("status").executes(ctx -> printStatus(ctx, chunkyThrottle)))
                .then(Commands.literal("debug")
                        .executes(ctx -> printDebug(ctx, chunkyThrottle, mineColoniesThrottle, governor, hiccupMeter, stallSensor)))
                .then(chunky)
                .then(preset));
    }

    private static LiteralArgumentBuilder<CommandSourceStack> modeCommands() {
        LiteralArgumentBuilder<CommandSourceStack> mode = Commands.literal("mode");
        for (ChunkyMode value : ChunkyMode.values()) {
            mode.then(Commands.literal(value.name().toLowerCase(Locale.ROOT))
                    .executes(ctx -> setMode(ctx, value)));
        }
        return mode;
    }

    public static boolean canUse(CommandSourceStack source) {
        if (source.hasPermission(2)) {
            return true;
        }
        return source.getEntity() instanceof ServerPlayer player
                && source.getServer().isSingleplayerOwner(player.getGameProfile());
    }

    private static int printStatus(CommandContext<CommandSourceStack> context, ChunkyThrottle chunkyThrottle) {
        ServerLoadSnapshot snapshot = ServerLoadMonitor.INSTANCE.snapshot();
        long stallMs = ServerLoadMonitor.INSTANCE.currentStallMillis();
        List<String> held = chunkyThrottle.heldWorlds();
        String line = String.format(Locale.ROOT, "Disconnectum: tick %.1f ms, lag %.1f ms, peak %.1f ms%s, %s%s",
                snapshot.smoothedTickMillis(), snapshot.smoothedLagMillis(), snapshot.peakTickMillis(),
                stallMs > 0L ? ", stall " + stallMs + " ms" : "",
                snapshot.overloaded() ? "OVERLOADED for " + snapshot.overloadedForMillis() + " ms" : "healthy",
                held.isEmpty() ? "" : ", Chunky held: " + String.join(", ", held));
        reply(context, Component.literal(line));
        return 1;
    }

    private static int printDebug(CommandContext<CommandSourceStack> context,
                                  ChunkyThrottle chunkyThrottle,
                                  MineColoniesThrottle mineColoniesThrottle,
                                  WorkerThreadGovernor governor,
                                  HiccupMeter hiccupMeter,
                                  StallSensor stallSensor) {
        for (String line : DiagnosticsReport.lines(context.getSource().getServer(),
                chunkyThrottle, mineColoniesThrottle, governor, hiccupMeter, stallSensor)) {
            reply(context, Component.literal(line));
        }
        return 1;
    }

    private static int continueChunky(CommandContext<CommandSourceStack> context, ChunkyThrottle chunkyThrottle) {
        DisconnectumConfig.Chunky cfg = DisconnectumConfig.get().chunky();
        boolean unavailable = chunkyThrottle.heldWorlds().isEmpty()
                && (cfg.mode() == ChunkyMode.OFF || chunkyThrottle.runningTaskCount() < 0);
        if (unavailable) {
            reply(context, Component.translatableWithFallback("disconnectum.command.continue.unavailable",
                    "Chunky is not active or Chunky mode is OFF; nothing to continue."));
            return 1;
        }
        chunkyThrottle.continueAndMute();
        reply(context, Component.translatableWithFallback("disconnectum.command.continue",
                "Chunky keeps running. Disconnectum stays quiet for %s minutes. Stand still to avoid loading more chunks.",
                cfg.ignoreMinutes()));
        return 1;
    }

    private static int stopChunky(CommandContext<CommandSourceStack> context, ChunkyThrottle chunkyThrottle) {
        int paused = chunkyThrottle.stopRunningTasks();
        reply(context, Component.translatableWithFallback("disconnectum.command.stop",
                "Paused %s Chunky task(s). Run /disconnectum chunky continue to resume them.",
                paused));
        return 1;
    }

    private static int setMode(CommandContext<CommandSourceStack> context, ChunkyMode mode) {
        try {
            DisconnectumConfig.setChunkyMode(mode);
        } catch (IllegalStateException exception) {
            return fail(context);
        }
        reply(context, Component.translatableWithFallback("disconnectum.command.mode",
                "Chunky mode is now %s (saved to config, no restart needed).", mode.name()));
        return 1;
    }

    private static int applyPreset(CommandContext<CommandSourceStack> context, ConfigPreset preset) {
        try {
            DisconnectumConfig.applyPreset(preset);
        } catch (IllegalStateException exception) {
            return fail(context);
        }
        reply(context, Component.translatableWithFallback("disconnectum.command.preset",
                "Preset '%s' applied and saved. It takes effect immediately.", preset.commandName()));
        if (DisconnectumConfig.isChunkyRestartRequired()) {
            int pendingCap = preset.settings().chunkyMaxWorkingCount();
            if (pendingCap > 0) {
                reply(context, Component.translatableWithFallback("disconnectum.command.restart",
                        "Restart the game for the Chunky limit of %s simultaneous chunks to take effect.",
                        pendingCap));
            } else {
                reply(context, Component.translatableWithFallback("disconnectum.command.restart.cleared",
                        "Restart the game to remove the Chunky concurrency cap applied at startup."));
            }
        }
        return 1;
    }

    private static int fail(CommandContext<CommandSourceStack> context) {
        context.getSource().sendFailure(Component.translatableWithFallback("disconnectum.command.failed",
                "The Disconnectum config is not loaded yet; try again in a moment."));
        return 0;
    }

    private static void reply(CommandContext<CommandSourceStack> context, Component message) {
        context.getSource().sendSuccess(() -> message, false);
    }
}
