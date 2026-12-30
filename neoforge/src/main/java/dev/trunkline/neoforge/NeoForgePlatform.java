package dev.trunkline.neoforge;

import dev.trunkline.platform.BlockMenuFactory;
import dev.trunkline.platform.Platform;
import java.nio.file.Path;
import net.minecraft.core.BlockPos;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.item.CreativeModeTab;
import net.neoforged.fml.ModList;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.common.CommonHooks;
import net.neoforged.neoforge.common.util.BlockSnapshot;
import net.neoforged.neoforge.event.EventHooks;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.common.extensions.IMenuTypeExtension;
import net.neoforged.neoforge.network.PacketDistributor;

/** The NeoForge binding of {@link Platform}. */
final class NeoForgePlatform implements Platform {
    @Override
    public Path configDir() {
        return FMLPaths.CONFIGDIR.get();
    }

    @Override
    public boolean isModLoaded(String id) {
        return ModList.get().isLoaded(id);
    }

    @Override
    public CreativeModeTab.Builder creativeTab() {
        return CreativeModeTab.builder();
    }

    @Override
    public <M extends AbstractContainerMenu> MenuType<M> blockMenu(BlockMenuFactory<M> factory) {
        return IMenuTypeExtension.create((id, inventory, data) -> factory.create(id, inventory, data.readBlockPos()));
    }

    @Override
    public void openBlockMenu(ServerPlayer player, MenuProvider menu, BlockPos pos) {
        player.openMenu(menu, pos);
    }

    @Override
    public boolean canSend(ServerPlayer player, CustomPacketPayload.Type<?> type) {
        return player.connection.hasChannel(type);
    }

    @Override
    public void send(ServerPlayer player, CustomPacketPayload payload) {
        PacketDistributor.sendToPlayer(player, payload);
    }

    @Override
    public boolean place(ServerPlayer player, BlockPos pos, BlockState state) {
        var level = player.serverLevel();
        var before = BlockSnapshot.create(level.dimension(), level, pos);
        if (!level.setBlock(pos, state, Block.UPDATE_ALL)) return false;
        if (!EventHooks.onBlockPlace(player, before, Direction.UP)) return true;
        level.restoringBlockSnapshots = true;
        try {
            before.restore(Block.UPDATE_ALL);
        } finally {
            level.restoringBlockSnapshots = false;
        }
        return false;
    }

    @Override
    public boolean undoingPlacement(ServerLevel level) {
        return level.restoringBlockSnapshots;
    }

    @Override
    public boolean mayBreak(ServerPlayer player, BlockPos pos) {
        var level = player.serverLevel();
        return !CommonHooks.fireBlockBreak(level, player.gameMode.getGameModeForPlayer(), player, pos,
                level.getBlockState(pos)).isCanceled();
    }
}
