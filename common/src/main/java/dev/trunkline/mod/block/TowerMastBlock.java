package dev.trunkline.mod.block;

import com.mojang.serialization.MapCodec;
import dev.trunkline.core.graph.Face;
import dev.trunkline.core.graph.Medium;
import dev.trunkline.core.graph.NodeKind;
import dev.trunkline.core.graph.NodePos;
import dev.trunkline.core.graph.NodeSpec;
import dev.trunkline.mod.net.NetworkService;
import java.util.Map;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.VoxelShape;

/** A lattice section. Stacked on top of a radio tower it extends the tower's range. */
public final class TowerMastBlock extends Block implements NetworkBlock {
    private static final VoxelShape SHAPE = Block.box(3, 0, 3, 13, 16, 13);
    private final MapCodec<TowerMastBlock> codec = simpleCodec(TowerMastBlock::new);

    public TowerMastBlock(Properties properties) {
        super(properties);
        registerDefaultState(DeviceStates.defaults(stateDefinition.any()));
    }

    @Override
    protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        builder.add(Lights.PROPERTY, DeviceStates.TOP);
    }

    @Override
    protected MapCodec<TowerMastBlock> codec() {
        return codec;
    }

    @Override
    public BlockState getStateForPlacement(BlockPlaceContext context) {
        return defaultBlockState().setValue(DeviceStates.TOP,
                !context.getLevel().getBlockState(context.getClickedPos().above()).is(this));
    }

    /** Only the top mast of a stack carries the aviation lamp. */
    @Override
    protected BlockState updateShape(BlockState state, Direction direction, BlockState neighbor, LevelAccessor level,
            BlockPos pos, BlockPos neighborPos) {
        return direction == Direction.UP ? state.setValue(DeviceStates.TOP, !neighbor.is(this)) : state;
    }

    @Override
    protected VoxelShape getShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
        return SHAPE;
    }

    @Override
    public NodeSpec nodeSpec(NodePos pos, UUID owner) {
        return new NodeSpec(pos, NodeKind.TOWER_MAST, Medium.NONE, Face.ALL_MASK, Map.of());
    }

    @Override
    protected void onPlace(BlockState state, Level level, BlockPos pos, BlockState old, boolean moved) {
        if (old.is(this) || !(level instanceof ServerLevel server)) return;
        var service = NetworkService.current();
        if (service != null) service.blockPlaced(server, pos, this, null);
    }

    @Override
    protected void onRemove(BlockState state, Level level, BlockPos pos, BlockState replacement, boolean moved) {
        if (!replacement.is(this) && level instanceof ServerLevel server) {
            var service = NetworkService.current();
            if (service != null) service.blockRemoved(server, pos);
        }
        super.onRemove(state, level, pos, replacement, moved);
    }
}
