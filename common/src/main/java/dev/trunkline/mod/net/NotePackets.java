package dev.trunkline.mod.net;

import dev.trunkline.core.engine.NetException;
import dev.trunkline.mod.TrunklineMod;
import dev.trunkline.mod.block.DeviceBlockEntity;
import dev.trunkline.mod.block.Lights;
import dev.trunkline.mod.device.DeviceNames;
import dev.trunkline.mod.gui.Access;
import dev.trunkline.mod.gui.Permissions;
import dev.trunkline.mod.gui.screen.Health;
import dev.trunkline.platform.PayloadSink;
import dev.trunkline.platform.Platform;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.level.ServerPlayer;

/**
 * An open device screen asks, once a second, what its device's red or blue light stands for. The answer is what
 * the light check found, so it says nothing which the block does not show already.
 */
public final class NotePackets {
    private static final int MAX_ARGS = 4;
    /** A screen asks once a second; a name is typed now and then. */
    private static final int PACKETS_PER_SECOND = 10;

    /** Server thread only: the second and the count in it. A player who has left is forgotten with their entity. */
    private static final Map<ServerPlayer, long[]> SENT = new WeakHashMap<>();

    public record Ask(BlockPos pos) implements CustomPacketPayload {
        public static final Type<Ask> TYPE = new Type<>(TrunklineMod.id("note_ask"));
        static final StreamCodec<FriendlyByteBuf, Ask> CODEC = StreamCodec.of((buf, ask) -> buf.writeBlockPos(ask.pos),
                buf -> new Ask(buf.readBlockPos()));

        @Override
        public Type<Ask> type() {
            return TYPE;
        }
    }

    /**
     * {@code key} is empty when nothing is wrong; {@code fault} tells red from blue. {@code name} is the device's
     * own name, "" if it has none or is locked for this player; {@code rename} whether they may change it.
     */
    public record Note(BlockPos pos, boolean fault, String key, List<String> args, String name, boolean rename)
            implements CustomPacketPayload {
        public static final Type<Note> TYPE = new Type<>(TrunklineMod.id("note"));
        static final StreamCodec<FriendlyByteBuf, Note> CODEC = StreamCodec.of((buf, note) -> {
            buf.writeBlockPos(note.pos);
            buf.writeBoolean(note.fault);
            buf.writeUtf(note.key, 128);
            buf.writeVarInt(note.args.size());
            note.args.forEach(arg -> buf.writeUtf(arg, 128));
            buf.writeUtf(note.name, 128);
            buf.writeBoolean(note.rename);
        }, buf -> {
            var pos = buf.readBlockPos();
            boolean fault = buf.readBoolean();
            var key = buf.readUtf(128);
            int count = buf.readVarInt();
            if (count < 0 || count > MAX_ARGS) throw new io.netty.handler.codec.DecoderException("too many");
            var args = new ArrayList<String>();
            for (int i = 0; i < count; i++) args.add(buf.readUtf(128));
            return new Note(pos, fault, key, args, buf.readUtf(128), buf.readBoolean());
        });

        @Override
        public Type<Note> type() {
            return TYPE;
        }
    }

    private NotePackets() {
    }

    /** Whether another packet of these from the player is acted on in this second. */
    public static boolean room(ServerPlayer player) {
        var sent = SENT.computeIfAbsent(player, key -> new long[] { -1, 0 });
        long second = player.server.getTickCount() / 20;
        if (sent[0] != second) {
            sent[0] = second;
            sent[1] = 0;
        }
        return ++sent[1] <= PACKETS_PER_SECOND;
    }

    /** The answer for one device, or null if the player is not at it. */
    public static Note note(ServerPlayer player, BlockPos pos) {
        var service = NetworkService.current();
        if (service == null || service.engine() == null || !player.serverLevel().isLoaded(pos)
                || player.position().distanceToSqr(pos.getCenter()) > Permissions.REACH * Permissions.REACH) {
            return null;
        }
        var node = Positions.node(player.level(), pos);
        // The light is there for anybody; the words behind it are not.
        var access = Access.may(service, player, node);
        if (access == Access.Level.LOCKED) return new Note(pos, false, "", List.of(), "", false);
        var entity = player.serverLevel().getBlockEntity(pos);
        var name = entity == null ? "" : DeviceNames.of(entity);
        boolean rename = entity instanceof DeviceBlockEntity && access == Access.Level.MANAGE;
        var condition = service.lights().condition(node);
        if (condition == null) return new Note(pos, false, "", List.of(), name, rename);
        Health.Msg sentence = condition.sentence();
        return new Note(pos, condition.level() == Lights.FAULT, sentence.key(), sentence.args(), name, rename);
    }

    /** A name typed on a device's screen. Nothing in it is trusted. */
    public record Rename(BlockPos pos, String name) implements CustomPacketPayload {
        public static final Type<Rename> TYPE = new Type<>(TrunklineMod.id("rename"));
        static final StreamCodec<FriendlyByteBuf, Rename> CODEC = StreamCodec.of((buf, rename) -> {
            buf.writeBlockPos(rename.pos);
            buf.writeUtf(rename.name, 128);
        }, buf -> new Rename(buf.readBlockPos(), buf.readUtf(128)));

        @Override
        public Type<Rename> type() {
            return TYPE;
        }
    }

    /** Gives the device the name if the player is at it and may change it; true if it was done. */
    public static boolean rename(ServerPlayer player, BlockPos pos, String name) {
        var note = note(player, pos);
        if (note == null || !note.rename() || player.isSpectator() || !player.isAlive()) return false;
        try {
            DeviceNames.set(player.serverLevel().getBlockEntity(pos), name);
        } catch (NetException e) {
            return false;
        }
        return true;
    }

    public static void register(PayloadSink sink) {
        sink.toServer(Ask.TYPE, Ask.CODEC, (ask, player) -> {
            if (!room(player)) return;
            var note = note(player, ask.pos());
            if (note != null) Platform.get().send(player, note);
        });
        sink.toClient(Note.TYPE, Note.CODEC);
        sink.toServer(Rename.TYPE, Rename.CODEC, (rename, player) -> {
            if (!room(player)) return;
            rename(player, rename.pos(), rename.name());
            var note = note(player, rename.pos());
            if (note != null) Platform.get().send(player, note);
        });
    }
}
