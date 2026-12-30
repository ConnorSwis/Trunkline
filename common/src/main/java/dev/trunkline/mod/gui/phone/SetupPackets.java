package dev.trunkline.mod.gui.phone;

import dev.trunkline.mod.TrunklineMod;
import dev.trunkline.mod.gui.screen.RecordCodec;
import dev.trunkline.platform.PayloadSink;
import io.netty.handler.codec.DecoderException;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/** The packets of "Set up this phone" and the search engine. Answers use {@link PhonePackets.Result}. */
public final class SetupPackets {
    private static final int MAX_BYTES = 2000;

    private static final StreamCodec<FriendlyByteBuf, SetupView> VIEW = RecordCodec.of(SetupView.class, 512, 8);
    private static final StreamCodec<FriendlyByteBuf, SetupAction> ACTION = RecordCodec.of(SetupAction.class, 300, 8);

    /** Server to client. */
    public record State(SetupView view) implements CustomPacketPayload {
        public static final Type<State> TYPE = new Type<>(TrunklineMod.id("phone_setup"));
        static final StreamCodec<FriendlyByteBuf, State> CODEC = StreamCodec.of((buf, p) -> VIEW.encode(buf, p.view),
                buf -> new State(VIEW.decode(buf)));

        @Override
        public Type<State> type() {
            return TYPE;
        }
    }

    /** Client to server. */
    public record Act(String phone, int seq, SetupAction action) implements CustomPacketPayload {
        public static final Type<Act> TYPE = new Type<>(TrunklineMod.id("phone_setup_act"));
        static final StreamCodec<FriendlyByteBuf, Act> CODEC = StreamCodec.of((buf, p) -> {
            buf.writeUtf(p.phone, 36);
            buf.writeVarInt(p.seq);
            ACTION.encode(buf, p.action);
        }, buf -> {
            if (buf.readableBytes() > MAX_BYTES) throw new DecoderException("setup action too large");
            return new Act(buf.readUtf(36), buf.readVarInt(), ACTION.decode(buf));
        });

        @Override
        public Type<Act> type() {
            return TYPE;
        }
    }

    private SetupPackets() {
    }

    static void register(PayloadSink sink) {
        sink.toClient(State.TYPE, State.CODEC);
        sink.toServer(Act.TYPE, Act.CODEC, (act, player) -> PhoneScreens.of(player.server)
                .setup().act(player, act.phone(), act.seq(), act.action()));
    }
}
