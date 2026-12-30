package dev.trunkline.platform;

import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/** What shared client code needs from the loader. Bound once by the loader's client entry point. */
public interface ClientPlatform {
    /** Whether the server can receive this payload; false when not in a world. */
    boolean canSend(CustomPacketPayload.Type<?> type);

    /** Sends a payload to the server. */
    void send(CustomPacketPayload payload);

    static void bind(ClientPlatform platform) {
        if (ClientPlatformBinding.bound != null) {
            throw new IllegalStateException("Trunkline: the client platform was bound twice");
        }
        ClientPlatformBinding.bound = platform;
    }

    static ClientPlatform get() {
        var platform = ClientPlatformBinding.bound;
        if (platform == null) {
            throw new IllegalStateException(
                    "Trunkline: the client platform is not bound; the loader's client entry point must bind it first");
        }
        return platform;
    }
}

final class ClientPlatformBinding {
    static volatile ClientPlatform bound;

    private ClientPlatformBinding() {
    }
}
