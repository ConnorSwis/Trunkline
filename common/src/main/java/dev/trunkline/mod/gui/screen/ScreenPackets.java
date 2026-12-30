package dev.trunkline.mod.gui.screen;

import dev.trunkline.mod.TrunklineMod;
import dev.trunkline.mod.net.NetworkService;
import dev.trunkline.platform.PayloadSink;
import io.netty.handler.codec.DecoderException;
import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.level.ServerPlayer;

/** The packets of the device screens: typed state down, typed actions up, and the answer to an action. */
public final class ScreenPackets {
    /** Limits on what a client may send. */
    public static final int MAX_STRING = 200;
    public static final int MAX_LIST = 16;
    public static final int MAX_BYTES = 2048;

    private static final StreamCodec<FriendlyByteBuf, ScreenView> VIEW = RecordCodec.of(ScreenView.class, 256, 512);
    private static final StreamCodec<FriendlyByteBuf, ScreenAction> ACTION =
            RecordCodec.of(ScreenAction.class, MAX_STRING, MAX_LIST);

    /** Server to client: show the screen ({@code open}), or update it if it is already shown. */
    public record State(boolean open, ScreenView view) implements CustomPacketPayload {
        public static final Type<State> TYPE = new Type<>(TrunklineMod.id("screen_state"));
        static final StreamCodec<FriendlyByteBuf, State> CODEC = StreamCodec.of((buf, state) -> {
            buf.writeBoolean(state.open);
            VIEW.encode(buf, state.view);
        }, buf -> new State(buf.readBoolean(), VIEW.decode(buf)));

        @Override
        public Type<State> type() {
            return TYPE;
        }
    }

    /** Server to client: whether an action was carried out, and what to tell the player. */
    public record Answer(boolean ok, boolean close, String key, String detail) implements CustomPacketPayload {
        public static final Type<Answer> TYPE = new Type<>(TrunklineMod.id("screen_answer"));
        static final StreamCodec<FriendlyByteBuf, Answer> CODEC = StreamCodec.of((buf, answer) -> {
            buf.writeBoolean(answer.ok);
            buf.writeBoolean(answer.close);
            buf.writeUtf(answer.key, 128);
            buf.writeUtf(answer.detail, 256);
        }, buf -> new Answer(buf.readBoolean(), buf.readBoolean(), buf.readUtf(128), buf.readUtf(256)));

        @Override
        public Type<Answer> type() {
            return TYPE;
        }
    }

    /** Client to server. {@code number} comes back with nothing; it is the revision the action was based on. */
    public record Act(BlockPos pos, int revision, ScreenAction action) implements CustomPacketPayload {
        public static final Type<Act> TYPE = new Type<>(TrunklineMod.id("screen_act"));
        public static final StreamCodec<FriendlyByteBuf, Act> CODEC = StreamCodec.of((buf, act) -> {
            buf.writeBlockPos(act.pos);
            buf.writeVarInt(act.revision);
            ACTION.encode(buf, act.action);
        }, buf -> {
            if (buf.readableBytes() > MAX_BYTES) throw new DecoderException("screen action too large");
            return new Act(buf.readBlockPos(), buf.readVarInt(), ACTION.decode(buf));
        });

        @Override
        public Type<Act> type() {
            return TYPE;
        }
    }

    private ScreenPackets() {
    }

    public static void register(PayloadSink sink) {
        sink.toClient(State.TYPE, State.CODEC);
        sink.toClient(Answer.TYPE, Answer.CODEC);
        sink.toServer(Act.TYPE, Act.CODEC, (act, player) -> {
            var service = NetworkService.current();
            if (service != null && service.engine() != null) {
                service.screens().act(player, act.pos(), act.revision(), act.action());
            }
        });
    }

    /** Forgets the screen of a player who disconnected. */
    public static void playerLeft(ServerPlayer player) {
        var service = NetworkService.current();
        if (service != null) service.screens().close(player);
        dev.trunkline.mod.gui.Unlocks.playerLeft(player);
    }
}
