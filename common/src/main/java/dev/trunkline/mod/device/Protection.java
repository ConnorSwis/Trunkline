package dev.trunkline.mod.device;

import dev.trunkline.mod.net.NetworkService;
import dev.trunkline.mod.net.Positions;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.BlockGetter;

/**
 * "Only the owner can remove it": such a block is broken, picked up, turned, reset and blown up by nobody but its
 * owner, operators and creative mode. A managed router always is one. Server only: a client cannot tell.
 */
public final class Protection {
    private Protection() {
    }

    /** Whether the device there is protected, whoever asks. */
    public static boolean on(BlockGetter level, BlockPos pos) {
        var service = NetworkService.current();
        return level instanceof ServerLevel world && service != null && service.engine() != null
                && service.engine().removalProtected(Positions.node(world, pos));
    }

    /** Whether the player is one who may not remove it. */
    public static boolean refuses(Player player, BlockGetter level, BlockPos pos) {
        return on(level, pos) && !player.isCreative() && !player.hasPermissions(2)
                && !(level.getBlockEntity(pos) instanceof DeviceHolder holder && player.getUUID().equals(holder.owner()));
    }

    /** As {@link #refuses}, and tells the player so. */
    public static boolean stops(Player player, BlockGetter level, BlockPos pos) {
        if (!refuses(player, level, pos)) return false;
        player.displayClientMessage(Component.translatable("gui.trunkline.device.protected"), true);
        return true;
    }
}
