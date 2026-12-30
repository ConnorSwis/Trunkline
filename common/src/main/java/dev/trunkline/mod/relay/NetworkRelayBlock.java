package dev.trunkline.mod.relay;

import com.mojang.serialization.MapCodec;
import dev.trunkline.mod.block.DeviceStates;
import dev.trunkline.mod.block.DeviceType;
import dev.trunkline.mod.block.FacingDeviceBlock;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;

/** A network relay: it reads and drives redstone on its six sides, for programs. */
public final class NetworkRelayBlock extends FacingDeviceBlock {
    private final MapCodec<NetworkRelayBlock> codec = simpleCodec(NetworkRelayBlock::new);

    public NetworkRelayBlock(Properties properties) {
        super(DeviceType.RELAY, properties);
    }

    @Override
    protected MapCodec<NetworkRelayBlock> codec() {
        return codec;
    }

    @Override
    public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
        return new NetworkRelayBlockEntity(pos, state);
    }

    @Override
    protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        super.createBlockStateDefinition(builder);
        builder.add(DeviceStates.POWERED);
    }

    /** Turning it, by wrench or otherwise, turns what it gives with it. */
    @Override
    protected void onPlace(BlockState state, Level level, BlockPos pos, BlockState old, boolean moved) {
        super.onPlace(state, level, pos, old, moved);
        if (old.is(this) && old.getValue(FACING) != state.getValue(FACING)
                && level.getBlockEntity(pos) instanceof NetworkRelayBlockEntity relay) {
            relay.turned(old.getValue(FACING), state.getValue(FACING));
        }
    }

    @Override
    protected void tick(BlockState state, ServerLevel level, BlockPos pos, RandomSource random) {
        if (level.getBlockEntity(pos) instanceof NetworkRelayBlockEntity relay) relay.announce();
    }

    @Override
    protected boolean isSignalSource(BlockState state) {
        return true;
    }

    /** {@code direction} points from the neighbour which asks to this block. */
    @Override
    protected int getSignal(BlockState state, BlockGetter level, BlockPos pos, Direction direction) {
        return level.getBlockEntity(pos) instanceof NetworkRelayBlockEntity relay
                ? relay.output(direction.getOpposite()) : 0;
    }

    @Override
    protected void neighborChanged(BlockState state, Level level, BlockPos pos, Block block, BlockPos from,
            boolean moved) {
        if (!level.isClientSide && level.getBlockEntity(pos) instanceof NetworkRelayBlockEntity relay) {
            relay.readInputs();
        }
    }
}
