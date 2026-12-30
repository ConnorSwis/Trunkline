package dev.trunkline.mod.fax;

import dev.trunkline.core.fax.FaxDocument;
import dev.trunkline.mod.TrunklineMod;
import dev.trunkline.mod.gui.screen.RecordCodec;
import dev.trunkline.platform.PayloadSink;
import io.netty.handler.codec.DecoderException;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/** The packets of the fax machine's screen: its state down, actions and their outcome. */
public final class FaxPackets {
    private static final int MAX_BYTES = 2048;
    private static final StreamCodec<FriendlyByteBuf, FaxView> VIEW =
            RecordCodec.of(FaxView.class, FaxDocument.MAX_PAGE_BYTES, 64);
    private static final StreamCodec<FriendlyByteBuf, FaxAction> ACTION = RecordCodec.of(FaxAction.class, 200, 1);

    public record State(FaxView view) implements CustomPacketPayload {
        public static final Type<State> TYPE = new Type<>(TrunklineMod.id("fax_state"));
        static final StreamCodec<FriendlyByteBuf, State> CODEC = StreamCodec.of(
                (buf, state) -> VIEW.encode(buf, state.view), buf -> new State(VIEW.decode(buf)));

        @Override
        public Type<State> type() {
            return TYPE;
        }
    }

    public record Answer(boolean ok, String key) implements CustomPacketPayload {
        public static final Type<Answer> TYPE = new Type<>(TrunklineMod.id("fax_answer"));
        static final StreamCodec<FriendlyByteBuf, Answer> CODEC = StreamCodec.of((buf, answer) -> {
            buf.writeBoolean(answer.ok);
            buf.writeUtf(answer.key, 128);
        }, buf -> new Answer(buf.readBoolean(), buf.readUtf(128)));

        @Override
        public Type<Answer> type() {
            return TYPE;
        }
    }

    public record Act(FaxAction action) implements CustomPacketPayload {
        public static final Type<Act> TYPE = new Type<>(TrunklineMod.id("fax_act"));
        static final StreamCodec<FriendlyByteBuf, Act> CODEC = StreamCodec.of(
                (buf, act) -> ACTION.encode(buf, act.action), buf -> {
                    if (buf.readableBytes() > MAX_BYTES) throw new DecoderException("fax action too large");
                    return new Act(ACTION.decode(buf));
                });

        @Override
        public Type<Act> type() {
            return TYPE;
        }
    }

    private FaxPackets() {
    }

    public static void register(PayloadSink sink) {
        sink.toClient(State.TYPE, State.CODEC);
        sink.toClient(Answer.TYPE, Answer.CODEC);
        sink.toServer(Act.TYPE, Act.CODEC, (act, player) -> FaxScreens.act(player, act.action()));
    }
}
