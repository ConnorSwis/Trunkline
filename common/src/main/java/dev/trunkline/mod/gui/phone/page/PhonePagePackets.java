package dev.trunkline.mod.gui.phone.page;

import dev.trunkline.mod.TrunklineMod;
import dev.trunkline.mod.gui.phone.PhoneScreens;
import dev.trunkline.mod.gui.screen.RecordCodec;
import dev.trunkline.platform.PayloadSink;
import io.netty.handler.codec.DecoderException;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.level.ServerPlayer;

/**
 * The packets of the pages. An action is answered with {@code PhonePackets.Result} under its {@code seq}.
 *
 * <p>Owner: phone.
 */
public final class PhonePagePackets {
    public static final int MAX_STRING = 2000;
    public static final int MAX_LIST = 64;
    public static final int MAX_BYTES = 8000;

    private static final StreamCodec<FriendlyByteBuf, PageView> VIEW =
            RecordCodec.of(PageView.class, MAX_STRING, MAX_LIST);
    private static final StreamCodec<FriendlyByteBuf, PageAction> ACTION =
            RecordCodec.of(PageAction.class, 512, 16);

    /** Server to client: a page of a carried phone changed. */
    public record State(String phone, int revision, PageView view) implements CustomPacketPayload {
        public static final Type<State> TYPE = new Type<>(TrunklineMod.id("phone_page"));
        static final StreamCodec<FriendlyByteBuf, State> CODEC = StreamCodec.of((buf, p) -> {
            buf.writeUtf(p.phone, 36);
            buf.writeVarInt(p.revision);
            VIEW.encode(buf, p.view);
        }, buf -> new State(buf.readUtf(36), buf.readVarInt(), VIEW.decode(buf)));

        @Override
        public Type<State> type() {
            return TYPE;
        }
    }

    public record Act(String phone, int seq, PageAction action) implements CustomPacketPayload {
        public static final Type<Act> TYPE = new Type<>(TrunklineMod.id("phone_page_act"));
        public static final StreamCodec<FriendlyByteBuf, Act> CODEC = StreamCodec.of((buf, p) -> {
            buf.writeUtf(p.phone, 36);
            buf.writeVarInt(p.seq);
            ACTION.encode(buf, p.action);
        }, buf -> {
            if (buf.readableBytes() > MAX_BYTES) throw new DecoderException("phone action too large");
            return new Act(buf.readUtf(36), buf.readVarInt(), ACTION.decode(buf));
        });

        @Override
        public Type<Act> type() {
            return TYPE;
        }
    }

    private PhonePagePackets() {
    }

    public static void register(PayloadSink sink) {
        sink.toClient(State.TYPE, State.CODEC);
        sink.toServer(Act.TYPE, Act.CODEC, PhonePagePackets::act);
    }

    private static void act(Act act, ServerPlayer player) {
        PhoneScreens.of(player.server).pageAct(player, act.phone, act.seq, act.action);
    }
}
