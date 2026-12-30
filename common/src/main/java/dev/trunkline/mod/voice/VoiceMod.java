package dev.trunkline.mod.voice;

import dev.trunkline.mod.net.NetworkService;
import dev.trunkline.platform.Platform;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

/** The voice layer in the server, driven by {@code Lifecycle}. Works without any voice mod: then nothing is relayed. */
public final class VoiceMod {
    private static volatile VoiceService service;
    private static volatile VoiceBackend backend;
    private static MinecraftServer server;

    private VoiceMod() {
    }

    /** Null before the server's first tick, or if networking is off. */
    static VoiceService service() {
        return service;
    }

    public static VoiceSnapshot snapshot() {
        var current = service;
        return current == null ? VoiceSnapshot.EMPTY : current.snapshot();
    }

    /** Set by the voice mod adapter while its server runs. */
    public static void backend(VoiceBackend running) {
        backend = running;
    }

    public static void serverTick(MinecraftServer current) {
        var network = NetworkService.current();
        if (network == null || network.server() != current || network.engine() == null) return;
        if (service == null || server != current) {
            server = current;
            service = new VoiceService(network.engine(), new MinecraftVoiceWorld(current), () -> backend,
                    Platform.get().isModLoaded("voicechat"));
        }
        service.tick();
    }

    /** The player died or left: every call on a device of theirs ends. */
    public static void playerLost(ServerPlayer player) {
        if (service != null) service.playerLost(player.getUUID());
    }

    public static void playerChangedWorld(ServerPlayer player) {
        if (service != null) service.checkDevices();
    }

    public static void serverStopped(MinecraftServer stopped) {
        if (server == stopped) {
            service = null;
            server = null;
        }
    }
}
