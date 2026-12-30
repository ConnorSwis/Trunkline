package dev.trunkline.mod.gui.phone;

import dev.trunkline.mod.TrunklineMod;
import dev.trunkline.mod.gui.screen.RecordCodec;
import dev.trunkline.platform.PayloadSink;
import io.netty.handler.codec.DecoderException;
import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.level.ServerPlayer;

/** The packets of the phone screens. Who is asking always comes from the connection. */
public final class PhonePackets {
    /** Limits on what a client may send. */
    public static final int MAX_STRING = 2000;
    public static final int MAX_LIST = 64;
    public static final int MAX_BYTES = 24_000;

    private static final StreamCodec<FriendlyByteBuf, PhoneView> VIEW = RecordCodec.of(PhoneView.class, 65_535, 4096);
    private static final StreamCodec<FriendlyByteBuf, DeskView> DESK = RecordCodec.of(DeskView.class, 512, 64);
    static final StreamCodec<FriendlyByteBuf, PhoneAction> ACTION =
            RecordCodec.of(PhoneAction.class, MAX_STRING, MAX_LIST);

    private static <T extends CustomPacketPayload> CustomPacketPayload.Type<T> named(String path) {
        return new CustomPacketPayload.Type<>(TrunklineMod.id(path));
    }

    /** Server to client: show the cellphone ({@code open}), or update it if it is shown. */
    public record State(boolean open, PhoneView view) implements CustomPacketPayload {
        public static final Type<State> TYPE = named("phone_state");
        static final StreamCodec<FriendlyByteBuf, State> CODEC = StreamCodec.of((buf, p) -> {
            buf.writeBoolean(p.open);
            VIEW.encode(buf, p.view);
        }, buf -> new State(buf.readBoolean(), VIEW.decode(buf)));

        @Override
        public Type<State> type() {
            return TYPE;
        }
    }

    public record Desk(boolean open, DeskView view) implements CustomPacketPayload {
        public static final Type<Desk> TYPE = named("phone_desk");
        static final StreamCodec<FriendlyByteBuf, Desk> CODEC = StreamCodec.of((buf, p) -> {
            buf.writeBoolean(p.open);
            DESK.encode(buf, p.view);
        }, buf -> new Desk(buf.readBoolean(), DESK.decode(buf)));

        @Override
        public Type<Desk> type() {
            return TYPE;
        }
    }

    /** Server to client: what became of an action. {@code close} shuts the screen. */
    public record Result(int seq, boolean ok, boolean close, String key) implements CustomPacketPayload {
        public static final Type<Result> TYPE = named("phone_result");
        static final StreamCodec<FriendlyByteBuf, Result> CODEC = StreamCodec.of((buf, p) -> {
            buf.writeVarInt(p.seq);
            buf.writeBoolean(p.ok);
            buf.writeBoolean(p.close);
            buf.writeUtf(p.key, 128);
        }, buf -> new Result(buf.readVarInt(), buf.readBoolean(), buf.readBoolean(), buf.readUtf(128)));

        @Override
        public Type<Result> type() {
            return TYPE;
        }
    }

    /**
     * Server to client: a carried phone started or stopped ringing. {@code kind} is "call", "waiting" (a second
     * caller) or "offer" (somebody asks to connect you elsewhere: nothing but the open phone can answer that).
     */
    public record Ring(String phone, String callId, String caller, boolean ringing, String kind)
            implements CustomPacketPayload {
        public static final Type<Ring> TYPE = named("phone_ring");
        static final StreamCodec<FriendlyByteBuf, Ring> CODEC = StreamCodec.of((buf, p) -> {
            buf.writeUtf(p.phone, 36);
            buf.writeUtf(p.callId, 128);
            buf.writeUtf(p.caller, 256);
            buf.writeBoolean(p.ringing);
            buf.writeUtf(p.kind, 16);
        }, buf -> new Ring(buf.readUtf(36), buf.readUtf(128), buf.readUtf(256), buf.readBoolean(), buf.readUtf(16)));

        @Override
        public Type<Ring> type() {
            return TYPE;
        }
    }

    /** Server to client: a text arrived. */
    public record Note(String phone, String peer, String from, String text, boolean verified) implements CustomPacketPayload {
        public static final Type<Note> TYPE = named("phone_note");
        static final StreamCodec<FriendlyByteBuf, Note> CODEC = StreamCodec.of((buf, p) -> {
            buf.writeUtf(p.phone, 36);
            buf.writeUtf(p.peer, 256);
            buf.writeUtf(p.from, 256);
            buf.writeUtf(p.text, 600);
            buf.writeBoolean(p.verified);
        }, buf -> new Note(buf.readUtf(36), buf.readUtf(256), buf.readUtf(256), buf.readUtf(600), buf.readBoolean()));

        @Override
        public Type<Note> type() {
            return TYPE;
        }
    }

    /** Server to client: the saved password of a network stopped working. */
    public record PasswordChanged(String phone, String ssid) implements CustomPacketPayload {
        public static final Type<PasswordChanged> TYPE = named("phone_password_changed");
        static final StreamCodec<FriendlyByteBuf, PasswordChanged> CODEC = StreamCodec.of((buf, p) -> {
            buf.writeUtf(p.phone, 36);
            buf.writeUtf(p.ssid, 256);
        }, buf -> new PasswordChanged(buf.readUtf(36), buf.readUtf(256)));

        @Override
        public Type<PasswordChanged> type() {
            return TYPE;
        }
    }

    /**
     * Server to client: a line about a call. {@code kind} is "missed", "declined" (both offer a text to
     * {@code peer}) or "joined" (a conference changed).
     */
    public record Told(String phone, String kind, String who, String peer) implements CustomPacketPayload {
        public static final Type<Told> TYPE = named("phone_told");
        static final StreamCodec<FriendlyByteBuf, Told> CODEC = StreamCodec.of((buf, p) -> {
            buf.writeUtf(p.phone, 36);
            buf.writeUtf(p.kind, 16);
            buf.writeUtf(p.who, 512);
            buf.writeUtf(p.peer, 256);
        }, buf -> new Told(buf.readUtf(36), buf.readUtf(16), buf.readUtf(512), buf.readUtf(256)));

        @Override
        public Type<Told> type() {
            return TYPE;
        }
    }

    /** Client to server, about a carried cellphone. */
    public record Act(String phone, int seq, PhoneAction action) implements CustomPacketPayload {
        public static final Type<Act> TYPE = named("phone_act");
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

    /** Client to server, about a phone block. */
    public record DeskAct(BlockPos pos, int seq, PhoneAction action) implements CustomPacketPayload {
        public static final Type<DeskAct> TYPE = named("phone_desk_act");
        public static final StreamCodec<FriendlyByteBuf, DeskAct> CODEC = StreamCodec.of((buf, p) -> {
            buf.writeBlockPos(p.pos);
            buf.writeVarInt(p.seq);
            ACTION.encode(buf, p.action);
        }, buf -> {
            if (buf.readableBytes() > MAX_BYTES) throw new DecoderException("phone action too large");
            return new DeskAct(buf.readBlockPos(), buf.readVarInt(), ACTION.decode(buf));
        });

        @Override
        public Type<DeskAct> type() {
            return TYPE;
        }
    }

    private PhonePackets() {
    }

    public static void register(PayloadSink sink) {
        sink.toClient(State.TYPE, State.CODEC);
        sink.toClient(Desk.TYPE, Desk.CODEC);
        sink.toClient(Result.TYPE, Result.CODEC);
        sink.toClient(Ring.TYPE, Ring.CODEC);
        sink.toClient(Told.TYPE, Told.CODEC);
        sink.toClient(Note.TYPE, Note.CODEC);
        sink.toClient(PasswordChanged.TYPE, PasswordChanged.CODEC);
        sink.toServer(Act.TYPE, Act.CODEC, (act, player) -> PhoneScreens.of(player.server)
                .act(player, act.phone(), act.seq(), act.action()));
        sink.toServer(DeskAct.TYPE, DeskAct.CODEC, (act, player) -> PhoneScreens.of(player.server)
                .deskAct(player, act.pos(), act.seq(), act.action()));
        SetupPackets.register(sink);
    }

    /** Forgets what the screens of a player who disconnected showed. */
    public static void playerLeft(ServerPlayer player) {
        PhoneScreens.of(player.server).forget(player);
    }
}
