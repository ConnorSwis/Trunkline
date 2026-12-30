package dev.trunkline.mod.locker;

import com.mojang.serialization.MapCodec;
import dev.trunkline.mod.block.DeviceBlock;
import dev.trunkline.mod.block.DeviceStates;
import dev.trunkline.mod.block.DeviceType;
import dev.trunkline.mod.net.Positions;
import net.minecraft.network.chat.Component;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Containers;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.HorizontalDirectionalBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.DirectionProperty;
import net.minecraft.world.phys.BlockHitResult;

/** The locker: a keypad for everybody, six slots for its owner. */
public final class LockerBlock extends DeviceBlock {
    public static final DirectionProperty FACING = HorizontalDirectionalBlock.FACING;

    private final MapCodec<LockerBlock> codec = simpleCodec(LockerBlock::new);

    public LockerBlock(Properties properties) {
        super(DeviceType.LOCKER, properties);
    }

    @Override
    protected MapCodec<LockerBlock> codec() {
        return codec;
    }

    @Override
    public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
        return new LockerBlockEntity(pos, state);
    }

    @Override
    protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        super.createBlockStateDefinition(builder);
        builder.add(FACING);
        DeviceStates.SLOTS.forEach(builder::add);
    }

    /** Two for each slot in use. */
    @Override
    protected int getAnalogOutputSignal(BlockState state, Level level, BlockPos pos) {
        int used = 0;
        for (var slot : DeviceStates.SLOTS) used += state.getValue(slot) ? 1 : 0;
        return used * 2;
    }

    @Override
    protected InteractionResult useWithoutItem(BlockState state, Level level, BlockPos pos, Player player,
            BlockHitResult hit) {
        if (level.isClientSide) return InteractionResult.SUCCESS;
        if (player instanceof ServerPlayer server && level.getBlockEntity(pos) instanceof LockerBlockEntity locker) {
            LockerScreens.open(server, locker);
        }
        return InteractionResult.CONSUME;
    }

    /** Only the owner and operators can mine it. Creative mode passes, as with every block. */
    @Override
    protected float getDestroyProgress(BlockState state, Player player, BlockGetter level, BlockPos pos) {
        if (level.getBlockEntity(pos) instanceof LockerBlockEntity locker && !locker.canManage(player)) {
            // Says why: without progress the block is never broken, so the break event never does.
            if (player instanceof ServerPlayer) {
                player.displayClientMessage(Component.translatable("gui.trunkline.locker.msg.denied"), true);
            }
            return 0;
        }
        return super.getDestroyProgress(state, player, level, pos);
    }

    @Override
    public void setPlacedBy(Level level, BlockPos pos, BlockState state, LivingEntity placer, ItemStack stack) {
        super.setPlacedBy(level, pos, state, placer, stack);
        if (level.getBlockEntity(pos) instanceof LockerBlockEntity locker && !level.isClientSide) locker.entry();
    }

    @Override
    protected void onRemove(BlockState state, Level level, BlockPos pos, BlockState replacement, boolean moved) {
        if (state.is(replacement.getBlock()) || !(level instanceof ServerLevel server)
                || !(level.getBlockEntity(pos) instanceof LockerBlockEntity locker)) {
            super.onRemove(state, level, pos, replacement, moved);
            return;
        }
        locker.closeViewers();
        var node = Positions.node(level, pos);
        // Parks the things and codes first, then the network forgets the node.
        super.onRemove(state, level, pos, replacement, moved);
        // What could not be parked falls out; parking leaves the slots empty.
        for (var each : locker.contents().list()) {
            Containers.dropItemStack(server, pos.getX(), pos.getY(), pos.getZ(), each);
        }
        locker.contents().clear();
        LockerData.get(server.getServer()).remove(node);
    }
}
