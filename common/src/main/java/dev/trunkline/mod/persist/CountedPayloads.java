package dev.trunkline.mod.persist;

import dev.trunkline.core.engine.Stats;
import dev.trunkline.platform.PayloadSink;
import java.util.function.BiConsumer;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.level.ServerPlayer;

/**
 * Counts the real bytes and packets of each payload into {@code core.engine.Stats}, by wrapping the codecs as they
 * are registered. The bytes on the wire stay the same.
 *
 * <p>Only the server's side is counted: what it encodes for players and what it decodes from them. A connection
 * inside one game (singleplayer) passes objects without encoding, so it counts nothing. Bytes are the payload's,
 * before compression and without the packet's id.
 *
 * <p>Owner: storage.
 */
public final class CountedPayloads {
    private CountedPayloads() {
    }

    public static PayloadSink wrap(PayloadSink sink) {
        return new PayloadSink() {
            @Override
            public <T extends CustomPacketPayload> void toClient(CustomPacketPayload.Type<T> type,
                    StreamCodec<? super RegistryFriendlyByteBuf, T> codec) {
                sink.toClient(type, counted(codec, type.id().getPath(), true));
            }

            @Override
            public <T extends CustomPacketPayload> void toServer(CustomPacketPayload.Type<T> type,
                    StreamCodec<? super RegistryFriendlyByteBuf, T> codec, BiConsumer<T, ServerPlayer> handler) {
                sink.toServer(type, counted(codec, type.id().getPath(), false), handler);
            }
        };
    }

    private static <T> StreamCodec<RegistryFriendlyByteBuf, T> counted(
            StreamCodec<? super RegistryFriendlyByteBuf, T> codec, String id, boolean toClient) {
        return StreamCodec.of((buffer, value) -> {
            int start = buffer.writerIndex();
            codec.encode(buffer, value);
            if (toClient) Stats.shared().payload(id, true, buffer.writerIndex() - start);
        }, buffer -> {
            int start = buffer.readerIndex();
            T value = codec.decode(buffer);
            if (!toClient) Stats.shared().payload(id, false, buffer.readerIndex() - start);
            return value;
        });
    }
}
