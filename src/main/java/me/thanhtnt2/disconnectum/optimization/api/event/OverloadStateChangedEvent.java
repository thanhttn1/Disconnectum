package me.thanhtnt2.disconnectum.optimization.api.event;

import me.thanhtnt2.disconnectum.optimization.api.ServerLoadSnapshot;
import net.minecraft.server.MinecraftServer;
import net.neoforged.bus.api.Event;

public class OverloadStateChangedEvent extends Event {

    private final MinecraftServer server;
    private final ServerLoadSnapshot snapshot;
    private final boolean overloaded;

    public OverloadStateChangedEvent(MinecraftServer server, ServerLoadSnapshot snapshot, boolean overloaded) {
        this.server = server;
        this.snapshot = snapshot;
        this.overloaded = overloaded;
    }

    public MinecraftServer getServer() {
        return server;
    }

    public ServerLoadSnapshot getSnapshot() {
        return snapshot;
    }

    public boolean isOverloaded() {
        return overloaded;
    }
}
