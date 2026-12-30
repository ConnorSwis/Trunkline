package dev.trunkline.mod.net;

import dev.trunkline.platform.PayloadSink;
import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/** What a client is told about cables. */
public final class CablePackets {
    private CablePackets() {
    }

    /** The player may not break what is at {@code pos}: it is, or holds, somebody's protected cable. */
    public record Refused(BlockPos pos) implements CustomPacketPayload {
        public static final Type<Refused> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath("trunkline", "cable_refused"));
        public static final StreamCodec<RegistryFriendlyByteBuf, Refused> CODEC = StreamCodec.of(
                (buf, value) -> FriendlyByteBuf.writeBlockPos(buf, value.pos), buf -> new Refused(buf.readBlockPos()));

        @Override
        public Type<Refused> type() {
            return TYPE;
        }
    }

    public static void register(PayloadSink sink) {
        sink.toClient(Refused.TYPE, Refused.CODEC);
    }
}
