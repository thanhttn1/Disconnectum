package me.thanhtnt2.disconnectum.optimization.compat;

import java.util.ArrayList;
import java.util.List;

import net.neoforged.fml.ModList;

public final class CompatRegistry {

    public static final String CHUNKY = "chunky";
    public static final String MINECOLONIES = "minecolonies";
    public static final String PACKET_FIXER = "packetfixer";
    public static final String KRYPTON_FNP = "krypton_fnp";
    public static final String THREAD_TWEAK = "threadtweak";
    public static final String MODERNFIX = "modernfix";
    public static final String TT20 = "tt20";
    public static final String SERVERCORE = "servercore";
    public static final String CONNECTIVITY = "connectivity";
    public static final String C2ME = "c2me";
    public static final String MOONRISE = "moonrise";

    private static final List<String> TRACKED_MODS = List.of(
            CHUNKY, MINECOLONIES, PACKET_FIXER, KRYPTON_FNP,
            THREAD_TWEAK, MODERNFIX, TT20, SERVERCORE,
            CONNECTIVITY, C2ME, MOONRISE);

    private CompatRegistry() {
    }

    public static boolean isLoaded(String modId) {
        // ModList.get() is null in standalone unit tests outside FML
        ModList list = ModList.get();
        return list != null && list.isLoaded(modId);
    }

    public static String modVersion(String modId) {
        ModList list = ModList.get();
        if (list == null) {
            return "unknown";
        }
        return list.getModContainerById(modId)
                .map(container -> container.getModInfo().getVersion().toString())
                .orElse("unknown");
    }

    public static boolean isChunkyLoaded() {
        return isLoaded(CHUNKY);
    }

    public static boolean isMineColoniesLoaded() {
        return isLoaded(MINECOLONIES);
    }

    public static boolean isPacketFixerLoaded() {
        return isLoaded(PACKET_FIXER);
    }

    public static boolean isKryptonFnpLoaded() {
        return isLoaded(KRYPTON_FNP);
    }

    public static boolean isThreadTweakLoaded() {
        return isLoaded(THREAD_TWEAK);
    }

    public static boolean isModernFixLoaded() {
        return isLoaded(MODERNFIX);
    }

    public static boolean isTt20Loaded() {
        return isLoaded(TT20);
    }

    public static boolean isServerCoreLoaded() {
        return isLoaded(SERVERCORE);
    }

    public static boolean isConnectivityLoaded() {
        return isLoaded(CONNECTIVITY);
    }

    public static boolean isC2meLoaded() {
        return isLoaded(C2ME);
    }

    public static boolean isMoonriseLoaded() {
        return isLoaded(MOONRISE);
    }

    public static List<String> detectedMods() {
        List<String> found = new ArrayList<>();
        for (String id : TRACKED_MODS) {
            if (isLoaded(id)) {
                found.add(id);
            }
        }
        return List.copyOf(found);
    }

    public static String summary() {
        List<String> found = detectedMods();
        return found.isEmpty() ? "none" : String.join(", ", found);
    }
}
