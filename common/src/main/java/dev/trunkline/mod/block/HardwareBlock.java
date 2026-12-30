package dev.trunkline.mod.block;

import com.mojang.serialization.MapCodec;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;

/** A router or switch: it shows its tier, how much is connected to it and whether it is locked. */
public final class HardwareBlock extends FacingDeviceBlock {
    private final MapCodec<HardwareBlock> codec = simpleCodec(p -> new HardwareBlock(type(), p));

    public HardwareBlock(DeviceType type, Properties properties) {
        super(type, properties);
    }

    @Override
    protected MapCodec<HardwareBlock> codec() {
        return codec;
    }

    @Override
    protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        super.createBlockStateDefinition(builder);
        builder.add(DeviceStates.TIER, DeviceStates.LINKS, DeviceStates.SECURED);
    }
}
