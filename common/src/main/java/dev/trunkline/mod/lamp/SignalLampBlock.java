package dev.trunkline.mod.lamp;

import com.mojang.serialization.MapCodec;
import dev.trunkline.mod.block.AccessPointBlock;
import dev.trunkline.mod.block.DeviceStates;
import dev.trunkline.mod.block.Lights;
import dev.trunkline.mod.device.DeviceHooks;
import java.util.EnumMap;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.ItemInteractionResult;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.DyeItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.block.BaseEntityBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.DirectionProperty;
import net.minecraft.world.level.storage.loot.LootParams;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * A small lamp on a floor, wall or ceiling. Left alone it copies the lights of the device it is fixed to; a player
 * or a program can give it a colour and a pattern of its own. It is not part of the network.
 */
public final class SignalLampBlock extends BaseEntityBlock {
    /** The side of the block it sits on; down is the floor. */
    public static final DirectionProperty FACE = AccessPointBlock.FACE;
    /** The model's boxes as it stands on a floor. */
    private static final AABB[] FLOOR = { new AABB(3, 0, 3, 13, 11, 13) };
    private static final EnumMap<Direction, VoxelShape> SHAPES = new EnumMap<>(Direction.class);

    static {
        for (var face : Direction.values()) {
            var shape = Shapes.empty();
            for (var box : FLOOR) {
                var b = AccessPointBlock.onto(box, face);
                shape = Shapes.or(shape, Block.box(b.minX, b.minY, b.minZ, b.maxX, b.maxY, b.maxZ));
            }
            SHAPES.put(face, shape);
        }
    }

    private final MapCodec<SignalLampBlock> codec = simpleCodec(SignalLampBlock::new);

    public SignalLampBlock(Properties properties) {
        super(properties);
        registerDefaultState(DeviceStates.defaults(stateDefinition.any()).setValue(FACE, Direction.DOWN));
    }

    @Override
    protected MapCodec<SignalLampBlock> codec() {
        return codec;
    }

    @Override
    protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        builder.add(FACE, DeviceStates.PATTERN);
    }

    @Override
    public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
        return new SignalLampBlockEntity(pos, state);
    }

    @Override
    protected RenderShape getRenderShape(BlockState state) {
        return RenderShape.MODEL;
    }

    @Override
    protected VoxelShape getShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
        return SHAPES.get(state.getValue(FACE));
    }

    @Override
    public BlockState getStateForPlacement(BlockPlaceContext context) {
        var face = context.getClickedFace().getOpposite();
        var host = context.getLevel().getBlockState(context.getClickedPos().relative(face));
        return defaultBlockState().setValue(FACE, face).setValue(DeviceStates.PATTERN, copied(host));
    }

    @Override
    protected BlockState rotate(BlockState state, Rotation rotation) {
        return state.setValue(FACE, rotation.rotate(state.getValue(FACE)));
    }

    @Override
    protected BlockState mirror(BlockState state, Mirror mirror) {
        return state.setValue(FACE, mirror.mirror(state.getValue(FACE)));
    }

    /** What a lamp which copies shows on {@code host}. */
    static DeviceStates.Pattern copied(BlockState host) {
        return host.hasProperty(Lights.PROPERTY) ? DeviceStates.Pattern.of(host.getValue(Lights.PROPERTY))
                : DeviceStates.Pattern.OFF;
    }

    /** A device was put down or taken away behind it. */
    @Override
    protected BlockState updateShape(BlockState state, Direction direction, BlockState neighbor, LevelAccessor level,
            BlockPos pos, BlockPos neighborPos) {
        if (direction != state.getValue(FACE) || !(level.getBlockEntity(pos) instanceof SignalLampBlockEntity lamp)
                || lamp.manual()) {
            return state;
        }
        return state.setValue(DeviceStates.PATTERN, copied(neighbor));
    }

    /** The lights of the device at {@code host} changed: the lamps fixed to it which copy follow. */
    public static void follow(ServerLevel level, BlockPos host) {
        for (var side : Direction.values()) {
            var pos = host.relative(side);
            var chunk = level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4);
            if (chunk == null) continue;
            var state = chunk.getBlockState(pos);
            if (state.getBlock() instanceof SignalLampBlock && state.getValue(FACE) == side.getOpposite()
                    && level.getBlockEntity(pos) instanceof SignalLampBlockEntity lamp) {
                lamp.refresh();
            }
        }
    }

    /** Dye colours it, shears give it back to the device. */
    @Override
    protected ItemInteractionResult useItemOn(ItemStack stack, BlockState state, Level level, BlockPos pos,
            Player player, InteractionHand hand, BlockHitResult hit) {
        boolean dye = stack.getItem() instanceof DyeItem;
        if (!dye && !stack.is(Items.SHEARS)) {
            // Only an empty hand cycles the pattern; anything else does what it does elsewhere.
            return stack.isEmpty() ? ItemInteractionResult.PASS_TO_DEFAULT_BLOCK_INTERACTION
                    : ItemInteractionResult.SKIP_DEFAULT_BLOCK_INTERACTION;
        }
        if (level.isClientSide) return ItemInteractionResult.SUCCESS;
        if (!(level.getBlockEntity(pos) instanceof SignalLampBlockEntity lamp)) return ItemInteractionResult.FAIL;
        if (!lamp.mayManage(player)) return refused(player);
        if (dye) {
            int rgb = ((DyeItem) stack.getItem()).getDyeColor().getTextureDiffuseColor() & 0xFFFFFF;
            if (lamp.manual() && lamp.rgb() == rgb) return ItemInteractionResult.CONSUME;
            lamp.colour(rgb);
            stack.consume(1, player);
        } else if (lamp.manual()) {
            lamp.clear();
            stack.hurtAndBreak(1, player, LivingEntity.getSlotForHand(hand));
        }
        return ItemInteractionResult.CONSUME;
    }

    @Override
    protected InteractionResult useWithoutItem(BlockState state, Level level, BlockPos pos, Player player,
            BlockHitResult hit) {
        if (level.isClientSide) return InteractionResult.SUCCESS;
        if (!(level.getBlockEntity(pos) instanceof SignalLampBlockEntity lamp)) return InteractionResult.FAIL;
        if (!lamp.mayManage(player)) {
            refused(player);
            return InteractionResult.CONSUME;
        }
        lamp.cycle();
        var next = level.getBlockState(pos).getValue(DeviceStates.PATTERN);
        player.displayClientMessage(Component.translatable("block.trunkline.signal_lamp.pattern",
                Component.translatable("block.trunkline.signal_lamp.pattern." + next.getSerializedName())), true);
        return InteractionResult.CONSUME;
    }

    private static ItemInteractionResult refused(Player player) {
        player.displayClientMessage(Component.translatable("block.trunkline.signal_lamp.denied"), true);
        return ItemInteractionResult.CONSUME;
    }

    @Override
    public void setPlacedBy(Level level, BlockPos pos, BlockState state, LivingEntity placer, ItemStack stack) {
        if (level.isClientSide) return;
        if (!DeviceHooks.placed(level, pos, stack) && placer instanceof Player player
                && level.getBlockEntity(pos) instanceof SignalLampBlockEntity lamp) {
            lamp.setOwner(player.getUUID());
        }
        dev.trunkline.mod.device.DeviceNames.fromItem(level, pos, stack, placer);
    }

    @Override
    protected List<ItemStack> getDrops(BlockState state, LootParams.Builder params) {
        var kept = DeviceHooks.drops(state, params);
        return kept != null ? kept : super.getDrops(state, params);
    }

    @Override
    public BlockState playerWillDestroy(Level level, BlockPos pos, BlockState state, Player player) {
        DeviceHooks.playerDestroys(level, pos, state, player);
        return super.playerWillDestroy(level, pos, state, player);
    }

    @Override
    protected void onRemove(BlockState state, Level level, BlockPos pos, BlockState replacement, boolean moved) {
        if (!replacement.is(this) && level instanceof ServerLevel server) DeviceHooks.removing(server, pos);
        super.onRemove(state, level, pos, replacement, moved);
    }
}
