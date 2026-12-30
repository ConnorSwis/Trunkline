package dev.trunkline.mod.device;

import dev.trunkline.core.engine.NetException;
import dev.trunkline.mod.TrunklineMod;
import dev.trunkline.mod.gui.Access;
import dev.trunkline.mod.gui.Permissions;
import dev.trunkline.mod.net.NetworkService;
import dev.trunkline.mod.net.Positions;
import dev.trunkline.platform.PayloadSink;
import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.level.ServerPlayer;

/**
 * The one request behind "Reset" on every device screen. A screen asks for confirmation itself and then sends
 * {@link Reset} with its block's position; the server checks everything again.
 */
public final class DevicePackets {
    public record Reset(BlockPos pos) implements CustomPacketPayload {
        public static final Type<Reset> TYPE = new Type<>(TrunklineMod.id("device_reset"));
        static final StreamCodec<FriendlyByteBuf, Reset> CODEC = StreamCodec.of(
                (buf, reset) -> buf.writeBlockPos(reset.pos), buf -> new Reset(buf.readBlockPos()));

        @Override
        public Type<Reset> type() {
            return TYPE;
        }
    }

    private DevicePackets() {
    }

    public static void register(PayloadSink sink) {
        sink.toServer(Reset.TYPE, Reset.CODEC, (reset, player) -> reset(player, reset.pos()));
    }

    /** Server thread. Only the owner or an operator, within reach of a loaded device. */
    static void reset(ServerPlayer player, BlockPos pos) {
        var level = player.serverLevel();
        if (player.isSpectator() || !player.isAlive()
                || player.distanceToSqr(pos.getCenter()) > Permissions.REACH * Permissions.REACH
                || !level.isLoaded(pos) || !(level.getBlockEntity(pos) instanceof DeviceHolder holder)) {
            return;
        }
        var service = NetworkService.current();
        if (service != null && service.engine() != null
                && Access.locked(service, player, Positions.node(level, pos))) {
            player.displayClientMessage(Component.translatable("gui.trunkline.locked.open_first"), true);
            return;
        }
        boolean may = player.hasPermissions(2) || player.getUUID().equals(holder.owner())
                || service != null && service.engine() != null
                        && service.engine().node(Positions.node(level, pos)) != null
                        && Permissions.canManage(service, player, Positions.node(level, pos));
        if (!may || Protection.refuses(player, level, pos)) {
            player.displayClientMessage(Component.translatable("gui.trunkline.device.denied"), true);
            return;
        }
        try {
            if (DeviceVault.get(player.server).clear(level, pos, player.getUUID())) {
                player.displayClientMessage(Component.translatable("gui.trunkline.device.reset"), true);
            }
        } catch (NetException e) {
            player.displayClientMessage(Component.translatable("gui.trunkline.device.reset_refused"), true);
        }
    }
}
