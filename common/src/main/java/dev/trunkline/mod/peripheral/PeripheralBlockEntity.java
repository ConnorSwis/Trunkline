package dev.trunkline.mod.peripheral;

import dan200.computercraft.api.peripheral.IPeripheral;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;

/** A block entity which computers see as a peripheral; the loaders register each listed type. */
public abstract class PeripheralBlockEntity extends BlockEntity {
    protected PeripheralBlockEntity(BlockEntityType<?> type, BlockPos pos, BlockState state) {
        super(type, pos, state);
    }

    /** Server thread only; null for none. */
    public abstract IPeripheral peripheral();
}
