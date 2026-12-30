package dev.trunkline.mod.block;

import com.mojang.serialization.MapCodec;
import java.util.EnumMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.DirectionProperty;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * A small wireless unit on a floor, wall or ceiling. On a floor it is a tabletop router with antennas and turns with
 * its facing; elsewhere it is a flat unit and its facing is north.
 */
public final class AccessPointBlock extends FacingDeviceBlock {
    /** The side of the block it sits on; down is the floor. */
    public static final DirectionProperty FACE = DirectionProperty.create("face");

    /** The boxes of the flat unit on a wall or ceiling, as it would lie on a floor. */
    private static final AABB[] UNIT = { new AABB(4, 0, 3, 12, 3, 13), new AABB(3, 0, 4, 4, 3, 12),
            new AABB(12, 0, 4, 13, 3, 12) };
    private static final EnumMap<Direction, VoxelShape> SHAPES = new EnumMap<>(Direction.class);
    /** The tabletop router with its antennas, facing north. */
    private static final Shapes4 ROUTER = new Shapes4(new AABB(1, 0, 4, 15, 5, 14), new AABB(3, 5, 11, 13, 14, 14));
    private static final AABB ROUTER_BODY = new AABB(1, 0, 4, 15, 5, 14);

    static {
        for (var face : Direction.values()) {
            var shape = Shapes.empty();
            for (var box : UNIT) {
                var b = onto(box, face);
                shape = Shapes.or(shape, Block.box(b.minX, b.minY, b.minZ, b.maxX, b.maxY, b.maxZ));
            }
            SHAPES.put(face, shape);
        }
    }

    private final MapCodec<AccessPointBlock> codec = simpleCodec(AccessPointBlock::new);

    public AccessPointBlock(Properties properties) {
        super(DeviceType.ACCESS_POINT, properties);
        registerDefaultState(defaultBlockState().setValue(FACE, Direction.DOWN));
    }

    /** A box of a floor model, moved as the block state turns the model onto {@code face}. */
    public static AABB onto(AABB b, Direction face) {
        return switch (face) {
            case DOWN -> b;
            case UP -> new AABB(b.minX, 16 - b.maxY, 16 - b.maxZ, b.maxX, 16 - b.minY, 16 - b.minZ);
            // Onto the south wall the floor's north edge goes to the bottom; the other walls are turns of this.
            default -> Shapes4.turn(new AABB(b.minX, b.minZ, 16 - b.maxY, b.maxX, b.maxZ, 16 - b.minY),
                    face.getOpposite());
        };
    }

    @Override
    protected MapCodec<AccessPointBlock> codec() {
        return codec;
    }

    @Override
    protected VoxelShape getShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
        var face = state.getValue(FACE);
        return face == Direction.DOWN ? ROUTER.get(state.getValue(FacingDeviceBlock.FACING)) : SHAPES.get(face);
    }

    @Override
    public AABB body(BlockState state) {
        var face = state.getValue(FACE);
        return face == Direction.DOWN ? Shapes4.turn(ROUTER_BODY, state.getValue(FacingDeviceBlock.FACING))
                : onto(new AABB(3, 0, 3, 13, 3, 13), face);
    }

    @Override
    public BlockState getStateForPlacement(BlockPlaceContext context) {
        var face = context.getClickedFace().getOpposite();
        return defaultBlockState().setValue(FACE, face).setValue(FacingDeviceBlock.FACING,
                face == Direction.DOWN ? context.getHorizontalDirection().getOpposite() : Direction.NORTH);
    }

    @Override
    protected BlockState rotate(BlockState state, Rotation rotation) {
        var face = state.getValue(FACE);
        return face == Direction.DOWN ? super.rotate(state, rotation) : state.setValue(FACE, rotation.rotate(face));
    }

    @Override
    protected BlockState mirror(BlockState state, Mirror mirror) {
        var face = state.getValue(FACE);
        return face == Direction.DOWN ? super.mirror(state, mirror) : state.setValue(FACE, mirror.mirror(face));
    }

    @Override
    protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        super.createBlockStateDefinition(builder);
        builder.add(FACE, DeviceStates.SECURED, DeviceStates.CLIENTS);
    }
}
