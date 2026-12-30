package dev.trunkline.mod.fax;

import com.mojang.serialization.MapCodec;
import dev.trunkline.mod.Faults;
import dev.trunkline.mod.ModContent;
import dev.trunkline.mod.block.DeviceBlock;
import dev.trunkline.mod.block.DeviceStates;
import dev.trunkline.mod.block.DeviceType;
import dev.trunkline.mod.block.Shapes4;
import dev.trunkline.mod.device.DeviceHooks;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Containers;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.HorizontalDirectionalBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityTicker;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.DirectionProperty;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.VoxelShape;

/** A fax machine: sends the document put into it and prints what arrives. */
public final class FaxBlock extends DeviceBlock {
    public static final DirectionProperty FACING = HorizontalDirectionalBlock.FACING;
    private static final AABB BASE = new AABB(1, 0, 4, 15, 5, 15);
    /** Towards the front, the output tray up to the block's edge: a cable ends there and not over the tray. */
    private static final AABB FRONT = new AABB(3, 0, 0, 13, 2.5, 15);
    private static final Shapes4 SHAPES = new Shapes4(BASE, new AABB(3, 1, 0, 13, 3, 4),
            new AABB(1, 5, 10, 15, 7, 15), new AABB(4, 7, 13, 12, 13, 16));

    private final MapCodec<FaxBlock> codec = simpleCodec(FaxBlock::new);

    public FaxBlock(Properties properties) {
        super(DeviceType.FAX, properties);
    }

    @Override
    protected MapCodec<FaxBlock> codec() {
        return codec;
    }

    @Override
    public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
        return new FaxBlockEntity(pos, state);
    }

    @Override
    public <T extends BlockEntity> BlockEntityTicker<T> getTicker(Level level, BlockState state,
            BlockEntityType<T> type) {
        return level.isClientSide ? null
                : createTickerHelper(type, ModContent.FAX_ENTITY,
                        (l, pos, s, entity) -> tick(entity));
    }

    /** A fault of one machine must not stop the server. Every tick, so nothing is made unless it fails. */
    private static void tick(FaxBlockEntity entity) {
        try {
            entity.serverTick();
        } catch (RuntimeException e) {
            Faults.failed("fax machine at " + entity.getBlockPos(), e);
        }
    }

    @Override
    protected VoxelShape getShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
        return SHAPES.get(state.getValue(FACING));
    }

    @Override
    public AABB body(BlockState state) {
        return Shapes4.turn(BASE, state.getValue(FACING));
    }

    @Override
    public AABB body(BlockState state, Direction face) {
        return face == state.getValue(FACING) ? Shapes4.turn(FRONT, face) : body(state);
    }

    @Override
    protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        super.createBlockStateDefinition(builder);
        builder.add(FACING, DeviceStates.PAPER, DeviceStates.TRAY);
    }

    /** How many pages wait in the tray or for the printer, at most 15. */
    @Override
    protected int getAnalogOutputSignal(BlockState state, Level level, BlockPos pos) {
        return level.getBlockEntity(pos) instanceof FaxBlockEntity fax ? Math.min(15, fax.pagesWaiting()) : 0;
    }

    @Override
    protected InteractionResult useWithoutItem(BlockState state, Level level, BlockPos pos, Player player,
            BlockHitResult hit) {
        if (level.isClientSide) return InteractionResult.SUCCESS;
        if (player instanceof ServerPlayer serverPlayer && level.getBlockEntity(pos) instanceof FaxBlockEntity fax) {
            FaxScreens.open(serverPlayer, fax);
        }
        return InteractionResult.CONSUME;
    }

    @Override
    protected void onRemove(BlockState state, Level level, BlockPos pos, BlockState replacement, boolean moved) {
        // A parked machine keeps what is in its slots, so this comes first.
        if (!state.is(replacement.getBlock()) && level instanceof ServerLevel server) DeviceHooks.removing(server, pos);
        // Otherwise what is in the slots falls out; the block entity is then gone, so it can fall out only once.
        Containers.dropContentsOnDestroy(state, replacement, level, pos);
        super.onRemove(state, level, pos, replacement, moved);
    }
}
