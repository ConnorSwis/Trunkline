package dev.trunkline.mod.block;

import com.mojang.serialization.MapCodec;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;

/** A backbone terminal: its lens shows whether it is paired and the link is up. */
public final class BackboneBlock extends FacingDeviceBlock {
    private final MapCodec<BackboneBlock> codec = simpleCodec(BackboneBlock::new);

    public BackboneBlock(Properties properties) {
        super(DeviceType.BACKBONE, properties);
    }

    @Override
    protected MapCodec<BackboneBlock> codec() {
        return codec;
    }

    @Override
    protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        super.createBlockStateDefinition(builder);
        builder.add(DeviceStates.LINK);
    }
}
