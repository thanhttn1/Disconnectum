package me.thanhtnt2.disconnectum.optimization.api;

import net.minecraft.server.MinecraftServer;

public interface BackgroundWorkThrottle {

    void onOverloadBegin(MinecraftServer server, ServerLoadSnapshot snapshot);

    void onOverloadEnd(MinecraftServer server, ServerLoadSnapshot snapshot);

    default void onPeriodicTick(MinecraftServer server, ServerLoadSnapshot snapshot) {
    }

    default void onServerStopped() {
    }
}
