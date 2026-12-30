package dev.trunkline.mod.block;

import com.mojang.serialization.MapCodec;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.HorizontalDirectionalBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.BooleanProperty;
import net.minecraft.world.level.block.state.properties.DirectionProperty;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.VoxelShape;

/** A telephone for a desk, low and facing whoever placed it, or for a wall, facing away from it. It shows whether it rings or is in use, and a red dot for a missed call; while it rings it gives redstone power. */
public final class PhoneBlock extends DeviceBlock {
    public static final DirectionProperty FACING = HorizontalDirectionalBlock.FACING;
    /** Hung on a wall; its back is then opposite to {@link #FACING}. Like the access point, it needs no support. */
    public static final BooleanProperty WALL = BooleanProperty.create("wall");
    /** The desk phone: a wedge, low in front and high at the back, the handset on its left side. */
    private static final AABB BASE = new AABB(1, 0, 4, 14, 4, 16);
    private static final AABB BACK = new AABB(1, 4, 9, 14, 6, 16);
    /** The handset lies on its cradle, or, while somebody talks, on the table in front of the phone. */
    private static final Shapes4 SHAPES = new Shapes4(BASE, BACK, new AABB(9.5, 4, 4.5, 14, 9.5, 15.5));
    private static final Shapes4 OFF_CRADLE = new Shapes4(BASE, BACK, new AABB(0.5, 0, 0, 12.5, 3, 4));
    /** The wall phone: the case, and the handset on its cradle or hanging low beside it. */
    private static final AABB HUNG = new AABB(1, 3.5, 12, 14, 15.5, 16);
    private static final Shapes4 ON_HOOK = new Shapes4(HUNG, new AABB(9.5, 3.5, 9, 14, 15.5, 12));
    private static final Shapes4 OFF_HOOK = new Shapes4(HUNG, new AABB(9.5, 3.5, 11, 14, 15.5, 12),
            new AABB(11.75, 1, 9, 15.75, 12.5, 12.25));

    private final MapCodec<PhoneBlock> codec = simpleCodec(PhoneBlock::new);

    public PhoneBlock(Properties properties) {
        super(DeviceType.PHONE, properties);
        registerDefaultState(defaultBlockState().setValue(WALL, false));
    }

    /** Against the side of a block it is hung there; otherwise it stands, facing whoever placed it. */
    @Override
    public BlockState getStateForPlacement(BlockPlaceContext context) {
        var clicked = context.getClickedFace();
        return clicked.getAxis().isHorizontal()
                ? defaultBlockState().setValue(WALL, true).setValue(FACING, clicked)
                : super.getStateForPlacement(context);
    }

    @Override
    protected MapCodec<PhoneBlock> codec() {
        return codec;
    }

    @Override
    protected VoxelShape getShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
        boolean active = state.getValue(DeviceStates.CALL) == DeviceStates.Call.ACTIVE;
        var shapes = state.getValue(WALL) ? active ? OFF_HOOK : ON_HOOK : active ? OFF_CRADLE : SHAPES;
        return shapes.get(state.getValue(FACING));
    }

    @Override
    public AABB body(BlockState state) {
        return Shapes4.turn(state.getValue(WALL) ? HUNG : BASE, state.getValue(FACING));
    }

    @Override
    protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        super.createBlockStateDefinition(builder);
        builder.add(FACING, WALL, DeviceStates.CALL, DeviceStates.NOTICE);
    }

    /** Looking at the phone's screen is seeing the missed call. */
    @Override
    protected InteractionResult useWithoutItem(BlockState state, Level level, BlockPos pos, Player player,
            BlockHitResult hit) {
        if (level instanceof ServerLevel server && level.getBlockEntity(pos) instanceof DeviceBlockEntity entity
                && state.getValue(DeviceStates.NOTICE)) {
            entity.setNotice(false);
            DeviceStates.show(server, pos, state, state.setValue(DeviceStates.NOTICE, false));
        }
        return super.useWithoutItem(level.getBlockState(pos), level, pos, player, hit);
    }

    @Override
    protected boolean hasAnalogOutputSignal(BlockState state) {
        return true;
    }

    /** Idle 0, a missed call 5, in use 10, ringing 15. */
    @Override
    protected int getAnalogOutputSignal(BlockState state, Level level, BlockPos pos) {
        return switch (state.getValue(DeviceStates.CALL)) {
            case RINGING -> 15;
            case ACTIVE -> 10;
            case IDLE -> state.getValue(DeviceStates.NOTICE) ? 5 : 0;
        };
    }

    @Override
    protected boolean isSignalSource(BlockState state) {
        return true;
    }

    /** A ringing phone gives weak power on all sides. */
    @Override
    protected int getSignal(BlockState state, BlockGetter level, BlockPos pos, Direction side) {
        return state.getValue(DeviceStates.CALL) == DeviceStates.Call.RINGING ? 15 : 0;
    }
}
