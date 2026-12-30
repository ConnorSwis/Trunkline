package dev.trunkline.mod.block;

import com.mojang.serialization.MapCodec;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;

/** A network interface: it shows whether a running computer is bound to it. */
public final class NicBlock extends FacingDeviceBlock {
    private final MapCodec<NicBlock> codec = simpleCodec(NicBlock::new);

    public NicBlock(Properties properties) {
        super(DeviceType.NIC, properties);
    }

    @Override
    protected MapCodec<NicBlock> codec() {
        return codec;
    }

    @Override
    protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        super.createBlockStateDefinition(builder);
        builder.add(DeviceStates.COMPUTER);
    }
}
