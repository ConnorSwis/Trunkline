package dev.trunkline.mod.locker;

import dev.trunkline.mod.TrunklineMod;
import dev.trunkline.mod.gui.screen.RecordCodec;
import dev.trunkline.platform.PayloadSink;
import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.level.ServerPlayer;

/** The packets of the locker's screen. Who is asking always comes from the connection. */
public final class LockerPackets {
    public static final int MAX_STRING = 128;
    public static final int MAX_LIST = 16;

    private static final StreamCodec<FriendlyByteBuf, LockerView> VIEW =
            RecordCodec.of(LockerView.class, MAX_STRING, MAX_LIST);
    private static final StreamCodec<FriendlyByteBuf, LockerAction> ACTION =
            RecordCodec.of(LockerAction.class, MAX_STRING, MAX_LIST);

    /** Server to client: show the screen ({@code open}), or update it. */
    public record State(boolean open, BlockPos pos, LockerView view) implements CustomPacketPayload {
        public static final Type<State> TYPE = new Type<>(TrunklineMod.id("locker_view"));
        static final StreamCodec<FriendlyByteBuf, State> CODEC = StreamCodec.of((buf, p) -> {
            buf.writeBoolean(p.open);
            buf.writeBlockPos(p.pos);
            VIEW.encode(buf, p.view);
        }, buf -> new State(buf.readBoolean(), buf.readBlockPos(), VIEW.decode(buf)));

        @Override
        public Type<State> type() {
            return TYPE;
        }
    }

    public record Act(BlockPos pos, LockerAction action) implements CustomPacketPayload {
        public static final Type<Act> TYPE = new Type<>(TrunklineMod.id("locker_action"));
        public static final StreamCodec<FriendlyByteBuf, Act> CODEC = StreamCodec.of((buf, p) -> {
            buf.writeBlockPos(p.pos);
            ACTION.encode(buf, p.action);
        }, buf -> new Act(buf.readBlockPos(), ACTION.decode(buf)));

        @Override
        public Type<Act> type() {
            return TYPE;
        }
    }

    private LockerPackets() {
    }

    public static void register(PayloadSink sink) {
        sink.toClient(State.TYPE, State.CODEC);
        sink.toServer(Act.TYPE, Act.CODEC, LockerPackets::act);
    }

    private static void act(Act act, ServerPlayer player) {
        LockerScreens.act(player, act.pos, act.action);
    }
}
