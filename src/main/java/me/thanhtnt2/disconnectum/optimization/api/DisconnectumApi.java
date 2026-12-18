package me.thanhtnt2.disconnectum.optimization.api;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

import net.minecraft.resources.ResourceLocation;

public final class DisconnectumApi {

    private static final Map<ResourceLocation, BackgroundWorkThrottle> THROTTLES = new ConcurrentHashMap<>();
    private static final AtomicBoolean VIEW_BOUND = new AtomicBoolean();
    private static volatile ServerLoadView loadView = () -> ServerLoadSnapshot.IDLE;

    private DisconnectumApi() {
    }

    public static ServerLoadSnapshot getLoadSnapshot() {
        return loadView.snapshot();
    }

    public static boolean isServerOverloaded() {
        return loadView.isOverloaded();
    }

    public static long getCurrentStallMillis() {
        return loadView.currentStallMillis();
    }

    public static boolean isServerStalling() {
        return loadView.isStalling();
    }

    public static boolean registerThrottle(ResourceLocation id, BackgroundWorkThrottle throttle) {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(throttle, "throttle");
        return THROTTLES.putIfAbsent(id, throttle) == null;
    }

    public static boolean unregisterThrottle(ResourceLocation id) {
        return THROTTLES.remove(id) != null;
    }

    public static Collection<BackgroundWorkThrottle> getThrottles() {
        return List.copyOf(THROTTLES.values());
    }

    // internal bootstrap hook; first bind wins so addons can't replace the core view
    @Deprecated(forRemoval = false)
    public static void bindLoadView(ServerLoadView view) {
        Objects.requireNonNull(view, "view");
        if (VIEW_BOUND.compareAndSet(false, true)) {
            loadView = view;
        }
    }
}
