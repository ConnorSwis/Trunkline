package dev.trunkline.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import dev.trunkline.mod.Payloads;
import dev.trunkline.platform.ClientPayloadSink;
import dev.trunkline.platform.PayloadSink;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.level.ServerPlayer;
import org.junit.jupiter.api.Test;

/** A packet which the server sends and the client has no handler for is silently lost. */
class ClientPayloadsTest {
    @Test
    void everyPayloadSentToTheClientHasAHandler() {
        Set<String> declared = new TreeSet<>();
        Set<String> handled = new TreeSet<>();
        Payloads.register(new PayloadSink() {
            @Override
            public <T extends CustomPacketPayload> void toClient(CustomPacketPayload.Type<T> type,
                    StreamCodec<? super RegistryFriendlyByteBuf, T> codec) {
                declared.add(type.id().toString());
            }

            @Override
            public <T extends CustomPacketPayload> void toServer(CustomPacketPayload.Type<T> type,
                    StreamCodec<? super RegistryFriendlyByteBuf, T> codec, BiConsumer<T, ServerPlayer> handler) {
            }
        });
        ClientPayloads.register(new ClientPayloadSink() {
            @Override
            public <T extends CustomPacketPayload> void on(CustomPacketPayload.Type<T> type, Consumer<T> handler) {
                handled.add(type.id().toString());
            }
        });
        assertFalse(declared.isEmpty());
        assertEquals(declared, handled, "payloads declared toClient, against those ClientPayloads handles");
    }
}
