package dev.trunkline.mod.tap;

import com.mojang.serialization.MapCodec;
import dev.trunkline.mod.block.DeviceType;
import dev.trunkline.mod.block.FacingDeviceBlock;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;

/** A cable tap: a leaf on the cable which copies what passes to an attached computer. */
public final class CableTapBlock extends FacingDeviceBlock {
    private final MapCodec<CableTapBlock> codec = simpleCodec(CableTapBlock::new);

    public CableTapBlock(Properties properties) {
        super(DeviceType.TAP, properties);
    }

    @Override
    protected MapCodec<CableTapBlock> codec() {
        return codec;
    }

    @Override
    public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
        return new CableTapBlockEntity(pos, state);
    }
}
