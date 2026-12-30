package dev.trunkline.mod.gui;

import dev.trunkline.mod.TrunklineMod;
import dev.trunkline.mod.net.NetworkService;
import dev.trunkline.platform.PayloadSink;
import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/** The packets of the locked screen. Down goes the block's name and nothing else about the device. */
public final class LockedPackets {
    /** The longest password a screen sends, in characters. */
    public static final int MAX_PASSWORD = 64;

    /**
     * Server to client: show the locked screen. {@code message} is empty, "wrong" or "rate_limited";
     * {@code skipKey} names a button for what needs no password, or is empty.
     */
    public record Locked(BlockPos pos, String block, int tries, String message, String skipKey)
            implements CustomPacketPayload {
        public static final Type<Locked> TYPE = new Type<>(TrunklineMod.id("locked"));
        static final StreamCodec<FriendlyByteBuf, Locked> CODEC = StreamCodec.of((buf, locked) -> {
            buf.writeBlockPos(locked.pos);
            buf.writeUtf(locked.block, 128);
            buf.writeVarInt(locked.tries);
            buf.writeUtf(locked.message, 32);
            buf.writeUtf(locked.skipKey, 128);
        }, buf -> new Locked(buf.readBlockPos(), buf.readUtf(128), buf.readVarInt(), buf.readUtf(32),
                buf.readUtf(128)));

        @Override
        public Type<Locked> type() {
            return TYPE;
        }
    }

    /** Client to server: the password, or with {@code skip} the button beside it. */
    public record Unlock(BlockPos pos, String password, boolean skip) implements CustomPacketPayload {
        public static final Type<Unlock> TYPE = new Type<>(TrunklineMod.id("unlock"));
        public static final StreamCodec<FriendlyByteBuf, Unlock> CODEC = StreamCodec.of((buf, unlock) -> {
            buf.writeBlockPos(unlock.pos);
            buf.writeUtf(unlock.password, MAX_PASSWORD);
            buf.writeBoolean(unlock.skip);
        }, buf -> new Unlock(buf.readBlockPos(), buf.readUtf(MAX_PASSWORD), buf.readBoolean()));

        @Override
        public Type<Unlock> type() {
            return TYPE;
        }

        @Override
        public String toString() {
            return "Unlock[pos=" + pos + "]";
        }
    }

    private LockedPackets() {
    }

    public static void register(PayloadSink sink) {
        sink.toClient(Locked.TYPE, Locked.CODEC);
        sink.toServer(Unlock.TYPE, Unlock.CODEC, (unlock, player) -> {
            var service = NetworkService.current();
            if (service != null && service.engine() != null) {
                Unlocks.answer(service, player, unlock.pos(), unlock.password(), unlock.skip());
            }
        });
    }
}
