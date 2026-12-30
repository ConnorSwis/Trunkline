package dev.trunkline.mod.gui.screen;

import dev.trunkline.mod.TrunklineMod;
import dev.trunkline.platform.PayloadSink;
import dev.trunkline.platform.Platform;
import java.util.Map;
import java.util.WeakHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.level.ServerPlayer;

/** An open screen asks for the facts of its device; the answer holds limits and nothing a player wrote. */
public final class FactsPackets {
    public record Ask(BlockPos pos) implements CustomPacketPayload {
        public static final Type<Ask> TYPE = new Type<>(TrunklineMod.id("facts_ask"));
        static final StreamCodec<FriendlyByteBuf, Ask> CODEC = StreamCodec.of((buf, ask) -> buf.writeBlockPos(ask.pos),
                buf -> new Ask(buf.readBlockPos()));

        @Override
        public Type<Ask> type() {
            return TYPE;
        }
    }

    public record Info(FactsView view) implements CustomPacketPayload {
        public static final Type<Info> TYPE = new Type<>(TrunklineMod.id("facts"));
        private static final StreamCodec<FriendlyByteBuf, FactsView> VIEW = RecordCodec.of(FactsView.class, 256, 32);
        static final StreamCodec<FriendlyByteBuf, Info> CODEC = StreamCodec.of((buf, info) -> VIEW.encode(buf, info.view),
                buf -> new Info(VIEW.decode(buf)));

        @Override
        public Type<Info> type() {
            return TYPE;
        }
    }

    /** How many pages of facts one player is answered in a second; the limit of the fax screen's actions. */
    private static final int ASKS_PER_SECOND = 10;

    /** Server thread only. A player who has left is forgotten with their entity. */
    private static final Map<ServerPlayer, Asked> ASKED = new WeakHashMap<>();

    private static final class Asked {
        long second = -1;
        int count;
    }

    private FactsPackets() {
    }

    private static boolean room(ServerPlayer player) {
        var asked = ASKED.computeIfAbsent(player, key -> new Asked());
        long second = player.server.getTickCount() / 20;
        if (asked.second != second) {
            asked.second = second;
            asked.count = 0;
        }
        return ++asked.count <= ASKS_PER_SECOND;
    }

    public static void register(PayloadSink sink) {
        sink.toServer(Ask.TYPE, Ask.CODEC, (ask, player) -> {
            if (!room(player)) return;
            var view = Facts.of(player, ask.pos());
            if (view != null && Platform.get().canSend(player, Info.TYPE)) Platform.get().send(player, new Info(view));
        });
        sink.toClient(Info.TYPE, Info.CODEC);
    }
}
