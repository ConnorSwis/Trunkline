package dev.trunkline.mod.block;

import com.mojang.serialization.MapCodec;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;

/** A server rack: its blades show how many computers it keeps running. */
public final class RackBlock extends FacingDeviceBlock {
    private final MapCodec<RackBlock> codec = simpleCodec(RackBlock::new);

    public RackBlock(Properties properties) {
        super(DeviceType.RACK, properties);
    }

    @Override
    protected MapCodec<RackBlock> codec() {
        return codec;
    }

    @Override
    protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        super.createBlockStateDefinition(builder);
        builder.add(DeviceStates.LOAD);
    }
}
