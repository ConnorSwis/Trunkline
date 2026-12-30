package dev.trunkline.fabric.client;

import dev.trunkline.client.ClientLifecycle;
import dev.trunkline.platform.ClientPayloadSink;
import java.util.function.Consumer;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/** Fabric's ClientPayloadSink over ClientLifecycle.payloads. The payload types are registered by then. */
final class FabricClientPayloads implements ClientPayloadSink {
    private FabricClientPayloads() {
    }

    static void register() {
        ClientLifecycle.payloads(new FabricClientPayloads());
    }

    @Override
    public <T extends CustomPacketPayload> void on(CustomPacketPayload.Type<T> type, Consumer<T> handler) {
        // Fabric delivers on the client thread.
        ClientPlayNetworking.registerGlobalReceiver(type, (payload, context) -> handler.accept(payload));
    }
}
