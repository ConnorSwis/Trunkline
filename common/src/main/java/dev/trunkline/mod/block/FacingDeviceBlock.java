package dev.trunkline.mod.block;

import com.mojang.serialization.MapCodec;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.HorizontalDirectionalBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.DirectionProperty;

/** A device whose front faces whoever placed it. */
public class FacingDeviceBlock extends DeviceBlock {
    public static final DirectionProperty FACING = HorizontalDirectionalBlock.FACING;

    private final MapCodec<? extends FacingDeviceBlock> codec;

    public FacingDeviceBlock(DeviceType type, Properties properties) {
        super(type, properties);
        this.codec = simpleCodec(p -> new FacingDeviceBlock(type, p));
    }

    @Override
    protected MapCodec<? extends DeviceBlock> codec() {
        return codec;
    }

    @Override
    protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        super.createBlockStateDefinition(builder);
        builder.add(FACING);
    }
}
