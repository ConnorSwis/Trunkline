package dev.trunkline.mod.gui.services;

import dev.trunkline.mod.TrunklineMod;
import dev.trunkline.mod.gui.screen.RecordCodec;
import dev.trunkline.mod.net.NetworkService;
import dev.trunkline.platform.PayloadSink;
import io.netty.handler.codec.DecoderException;
import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

/** The packets of the registry, rack and analyzer screens. */
public final class ServicePackets {
    public static final int MAX_STRING = 128;
    public static final int MAX_BYTES = 1024;

    private static final StreamCodec<FriendlyByteBuf, ServiceView> VIEW = RecordCodec.of(ServiceView.class, 256, 256);
    private static final StreamCodec<FriendlyByteBuf, ServiceAction> ACTION =
            RecordCodec.of(ServiceAction.class, MAX_STRING, 1);

    public record State(boolean open, ServiceView view) implements CustomPacketPayload {
        public static final Type<State> TYPE = new Type<>(TrunklineMod.id("service_state"));
        static final StreamCodec<FriendlyByteBuf, State> CODEC = StreamCodec.of((buf, state) -> {
            buf.writeBoolean(state.open);
            VIEW.encode(buf, state.view);
        }, buf -> new State(buf.readBoolean(), VIEW.decode(buf)));

        @Override
        public Type<State> type() {
            return TYPE;
        }
    }

    public record Answer(boolean ok, boolean close, String key) implements CustomPacketPayload {
        public static final Type<Answer> TYPE = new Type<>(TrunklineMod.id("service_answer"));
        static final StreamCodec<FriendlyByteBuf, Answer> CODEC = StreamCodec.of((buf, answer) -> {
            buf.writeBoolean(answer.ok);
            buf.writeBoolean(answer.close);
            buf.writeUtf(answer.key, 128);
        }, buf -> new Answer(buf.readBoolean(), buf.readBoolean(), buf.readUtf(128)));

        @Override
        public Type<Answer> type() {
            return TYPE;
        }
    }

    public record Act(BlockPos pos, int revision, ServiceAction action) implements CustomPacketPayload {
        public static final Type<Act> TYPE = new Type<>(TrunklineMod.id("service_act"));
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

    private ServicePackets() {
    }

    public static void register(PayloadSink sink) {
        sink.toClient(State.TYPE, State.CODEC);
        sink.toClient(Answer.TYPE, Answer.CODEC);
        sink.toServer(Act.TYPE, Act.CODEC, (act, player) -> {
            var service = NetworkService.current();
            if (service != null && service.engine() != null) {
                ServiceScreens.of(service).act(player, act.pos(), act.revision(), act.action());
            }
        });
    }

    /** Forgets the screen of a player who disconnected. */
    public static void playerLeft(ServerPlayer player) {
        var service = NetworkService.current();
        if (service != null) ServiceScreens.of(service).close(player);
    }

    /** Once at the end of every server tick: open screens follow what changes by itself. */
    public static void serverTick(MinecraftServer server) {
        var service = NetworkService.current();
        if (service != null && service.server() == server && service.engine() != null) {
            ServiceScreens.of(service).tick();
        }
    }
}
