package dev.trunkline.mod.block;

import com.mojang.serialization.MapCodec;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;

/** The foot of a radio tower: a full cabinet with a plate on top for the mast. The antennas are on the top mast. */
public final class RadioTowerBlock extends FacingDeviceBlock {
    private final MapCodec<RadioTowerBlock> codec = simpleCodec(RadioTowerBlock::new);

    public RadioTowerBlock(Properties properties) {
        super(DeviceType.TOWER, properties);
    }

    @Override
    protected MapCodec<RadioTowerBlock> codec() {
        return codec;
    }

    @Override
    protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        super.createBlockStateDefinition(builder);
        builder.add(DeviceStates.SECURED, DeviceStates.CLIENTS);
    }
}
