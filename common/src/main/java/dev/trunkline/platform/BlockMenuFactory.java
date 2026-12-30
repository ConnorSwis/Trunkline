package dev.trunkline.platform;

import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.AbstractContainerMenu;

/** Makes a block's menu on the client from the position the server sent. */
@FunctionalInterface
public interface BlockMenuFactory<M extends AbstractContainerMenu> {
    M create(int containerId, Inventory inventory, BlockPos pos);
}
