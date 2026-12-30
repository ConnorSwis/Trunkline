package dev.trunkline.neoforge.client;

import dev.trunkline.client.ClientLifecycle;
import dev.trunkline.neoforge.NeoForgePayloads;
import dev.trunkline.platform.ClientPayloadSink;
import java.util.function.Consumer;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/** Fills NeoForgePayloads' clientbound table from ClientLifecycle.payloads. */
final class NeoForgeClientPayloads implements ClientPayloadSink {
    private NeoForgeClientPayloads() {
    }

    static void register() {
        ClientLifecycle.payloads(new NeoForgeClientPayloads());
    }

    @Override
    public <T extends CustomPacketPayload> void on(CustomPacketPayload.Type<T> type, Consumer<T> handler) {
        NeoForgePayloads.onClient(type, handler);
    }
}
