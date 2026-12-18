package me.thanhtnt2.disconnectum.optimization.config;

import net.neoforged.fml.event.config.ModConfigEvent;
import net.neoforged.neoforge.common.ModConfigSpec;

public final class DisconnectumClientConfig {

    private static final ModConfigSpec.Builder BUILDER = new ModConfigSpec.Builder();

    private static final ModConfigSpec.IntValue CLIENT_READ_TIMEOUT_SECONDS;
    private static final ModConfigSpec.BooleanValue FAST_REPLY_ON_REMOTE;

    static {
        BUILDER.comment("Client-only network timeout settings (remote servers and LAN hosts; singleplayer is unaffected).")
                .push("keepAlive");
        CLIENT_READ_TIMEOUT_SECONDS = BUILDER
                .comment("Seconds without packets from a remote server before disconnecting (vanilla: 30; 0 keeps vanilla).",
                        "Applied at channel init so Login and Configuration phases are covered too. Never lowers a higher timeout set by another mod.")
                .defineInRange("clientReadTimeoutSeconds", 90, 0, 600);
        FAST_REPLY_ON_REMOTE = BUILDER
                .comment("Answer keep-alives directly on the client Netty IO thread even while the window is frozen (e.g. window drag).",
                        "Leave false unless you need it; vanilla already replies from the network thread during normal play.")
                .define("fastReplyOnRemote", false);
        BUILDER.pop();
    }

    public static final ModConfigSpec SPEC = BUILDER.build();

    private static volatile Snapshot current = buildSnapshot();

    private DisconnectumClientConfig() {
    }

    public static Snapshot get() {
        return current;
    }

    public static void onConfigLoad(ModConfigEvent.Loading event) {
        if (event.getConfig().getSpec() == SPEC) {
            current = buildSnapshot();
        }
    }

    public static void onConfigReload(ModConfigEvent.Reloading event) {
        if (event.getConfig().getSpec() == SPEC) {
            current = buildSnapshot();
        }
    }

    private static Snapshot buildSnapshot() {
        return new Snapshot(read(CLIENT_READ_TIMEOUT_SECONDS), read(FAST_REPLY_ON_REMOTE));
    }

    private static <T> T read(ModConfigSpec.ConfigValue<T> value) {
        return SPEC.isLoaded() ? value.get() : value.getDefault();
    }

    public record Snapshot(int clientReadTimeoutSeconds, boolean fastReplyOnRemote) {
    }
}
