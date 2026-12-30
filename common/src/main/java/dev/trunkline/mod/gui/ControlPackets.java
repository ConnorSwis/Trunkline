package dev.trunkline.mod.gui;

import dev.trunkline.core.graph.NodePos;
import dev.trunkline.mod.TrunklineMod;
import dev.trunkline.mod.block.DeviceSettings;
import dev.trunkline.mod.net.NetworkService;
import dev.trunkline.mod.net.Positions;
import dev.trunkline.platform.PayloadSink;
import dev.trunkline.platform.Platform;
import java.util.Collections;
import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.level.ServerPlayer;

/**
 * Who controls a device, sent along with its screen: whether only the owner can remove it, and for a home router
 * whether it is managed, what the player has there and who manages it. And the one switch every screen with a
 * password page has alike.
 */
public final class ControlPackets {
    public record Control(BlockPos pos, boolean keep, boolean owner, boolean managed, boolean homeSet,
            boolean homeOnly, String manager) implements CustomPacketPayload {
        public static final Type<Control> TYPE = new Type<>(TrunklineMod.id("control"));
        static final StreamCodec<FriendlyByteBuf, Control> CODEC = StreamCodec.of((buf, c) -> {
            buf.writeBlockPos(c.pos);
            buf.writeBoolean(c.keep);
            buf.writeBoolean(c.owner);
            buf.writeBoolean(c.managed);
            buf.writeBoolean(c.homeSet);
            buf.writeBoolean(c.homeOnly);
            buf.writeUtf(c.manager, 64);
        }, buf -> new Control(buf.readBlockPos(), buf.readBoolean(), buf.readBoolean(), buf.readBoolean(),
                buf.readBoolean(), buf.readBoolean(), buf.readUtf(64)));

        @Override
        public Type<Control> type() {
            return TYPE;
        }
    }

    /** "Only the owner can remove it", on or off. */
    public record SetKeep(BlockPos pos, boolean on) implements CustomPacketPayload {
        public static final Type<SetKeep> TYPE = new Type<>(TrunklineMod.id("set_keep"));
        static final StreamCodec<FriendlyByteBuf, SetKeep> CODEC = StreamCodec.of((buf, s) -> {
            buf.writeBlockPos(s.pos);
            buf.writeBoolean(s.on);
        }, buf -> new SetKeep(buf.readBlockPos(), buf.readBoolean()));

        @Override
        public Type<SetKeep> type() {
            return TYPE;
        }
    }

    private ControlPackets() {
    }

    public static void register(PayloadSink sink) {
        sink.toClient(Control.TYPE, Control.CODEC);
        sink.toServer(SetKeep.TYPE, SetKeep.CODEC, (set, player) -> keep(player, set.pos(), set.on()));
    }

    /** Whether the player is the device's owner or an operator: who decides about removing and managing it. */
    public static boolean owns(NetworkService service, ServerPlayer player, NodePos pos) {
        return player.hasPermissions(2) || player.getUUID().equals(Permissions.owner(service, pos));
    }

    /** What the screen of the device at {@code pos} is to show about control. */
    public static Control control(NetworkService service, ServerPlayer player, BlockPos pos) {
        var node = Access.device(service, Positions.node(player.level(), pos));
        var engine = service.engine();
        var spec = engine.node(node);
        boolean managed = engine.managed(node);
        var owner = Permissions.owner(service, node);
        var cache = service.server().getProfileCache();
        var name = owner == null || cache == null ? "" : cache.get(owner).map(p -> p.getName()).orElse("");
        return new Control(pos, spec != null && spec.attribute(DeviceSettings.KEEP).equals("true") || managed,
                owns(service, player, node), managed, engine.homePasswordStamp(node) != null,
                Access.may(service, player, node) == Access.Level.HOME, managed ? name : "");
    }

    public static void send(NetworkService service, ServerPlayer player, BlockPos pos) {
        if (service.engine() != null && Platform.get().canSend(player, Control.TYPE)) {
            Platform.get().send(player, control(service, player, pos));
        }
    }

    /** Server thread. Only the owner or an operator who manages the device; nothing from the client is trusted. */
    public static boolean keep(ServerPlayer player, BlockPos pos, boolean on) {
        var service = NetworkService.current();
        var level = player.serverLevel();
        if (service == null || service.engine() == null || player.isSpectator() || !player.isAlive()
                || player.distanceToSqr(pos.getCenter()) > Permissions.REACH * Permissions.REACH
                || !level.isLoaded(pos)) {
            return false;
        }
        var node = Access.device(service, Positions.node(level, pos));
        if (service.engine().node(node) == null || Access.may(service, player, node) != Access.Level.MANAGE
                || !owns(service, player, node) || service.engine().managed(node)) {
            player.displayClientMessage(Component.translatable("gui.trunkline.device.denied"), true);
            return false;
        }
        service.changeSettings(node, Collections.singletonMap(DeviceSettings.KEEP, on ? "true" : null));
        dev.trunkline.mod.peripheral.DeviceWatch.changedBy(node, "player");
        send(service, player, pos);
        return true;
    }
}
