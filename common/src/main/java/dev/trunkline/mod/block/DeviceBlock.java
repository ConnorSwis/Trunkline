package dev.trunkline.mod.block;

import com.mojang.serialization.MapCodec;
import dev.trunkline.core.graph.NodePos;
import dev.trunkline.core.graph.NodeSpec;
import dev.trunkline.mod.ModContent;
import dev.trunkline.mod.device.DeviceHooks;
import dev.trunkline.mod.device.DeviceNames;
import dev.trunkline.mod.device.Protection;
import java.util.function.BiConsumer;
import net.minecraft.world.level.Explosion;
import dev.trunkline.mod.gui.Permissions;
import dev.trunkline.mod.item.UpgradeItem;
import dev.trunkline.mod.net.NetworkService;
import dev.trunkline.mod.net.Positions;
import java.util.List;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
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
import net.minecraft.world.level.block.BaseEntityBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.HorizontalDirectionalBlock;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.storage.loot.LootParams;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.VoxelShape;

/** A network device in one block. The placer owns it; using it opens its screen. */
public class DeviceBlock extends BaseEntityBlock implements NetworkBlock {
    private final DeviceType type;
    private final MapCodec<? extends DeviceBlock> codec;

    public DeviceBlock(DeviceType type, Properties properties) {
        super(properties);
        this.type = type;
        this.codec = simpleCodec(p -> new DeviceBlock(type, p));
        registerDefaultState(DeviceStates.defaults(stateDefinition.any()));
    }

    /** Subclasses add their own properties and call this. */
    @Override
    protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        builder.add(Lights.PROPERTY);
    }

    public DeviceType type() {
        return type;
    }

    @Override
    protected MapCodec<? extends DeviceBlock> codec() {
        return codec;
    }

    @Override
    protected VoxelShape getShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
        var shape = state.hasProperty(HorizontalDirectionalBlock.FACING)
                ? DeviceShapes.outline(type, state.getValue(HorizontalDirectionalBlock.FACING)) : null;
        return shape != null ? shape : super.getShape(state, level, pos, context);
    }

    // A device which fills its block has recesses in its model, and takes no part in occlusion (ModContent): without
    // these two the recessed faces would be drawn as if inside a solid block, in shadow.
    @Override
    protected float getShadeBrightness(BlockState state, BlockGetter level, BlockPos pos) {
        return 1.0F;
    }

    @Override
    protected boolean propagatesSkylightDown(BlockState state, BlockGetter level, BlockPos pos) {
        return true;
    }

    @Override
    public AABB body(BlockState state) {
        var body = state.hasProperty(HorizontalDirectionalBlock.FACING)
                ? DeviceShapes.body(type, state.getValue(HorizontalDirectionalBlock.FACING)) : null;
        return body != null ? body : NetworkBlock.super.body(state);
    }

    /** A device with a front faces whoever placed it. */
    @Override
    public BlockState getStateForPlacement(BlockPlaceContext context) {
        return DeviceStates.set(defaultBlockState(), HorizontalDirectionalBlock.FACING,
                context.getHorizontalDirection().getOpposite());
    }

    @Override
    protected BlockState rotate(BlockState state, Rotation rotation) {
        return state.hasProperty(HorizontalDirectionalBlock.FACING) ? state.setValue(HorizontalDirectionalBlock.FACING,
                rotation.rotate(state.getValue(HorizontalDirectionalBlock.FACING))) : state;
    }

    @Override
    protected BlockState mirror(BlockState state, Mirror mirror) {
        return state.hasProperty(HorizontalDirectionalBlock.FACING)
                ? state.rotate(mirror.getRotation(state.getValue(HorizontalDirectionalBlock.FACING))) : state;
    }

    @Override
    protected RenderShape getRenderShape(BlockState state) {
        return RenderShape.MODEL;
    }

    @Override
    public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
        return new DeviceBlockEntity(pos, state);
    }

    /** Every device but the phone, the fax machine and the locker reads by its lights. */
    @Override
    protected boolean hasAnalogOutputSignal(BlockState state) {
        return true;
    }

    @Override
    protected int getAnalogOutputSignal(BlockState state, Level level, BlockPos pos) {
        return DeviceStates.comparator(state.getValue(Lights.PROPERTY));
    }

    @Override
    public NodeSpec nodeSpec(NodePos pos, UUID owner) {
        if (type.kind() == null) return null;
        var attributes = DeviceSettings.defaults(type, pos, owner);
        if (owner != null) attributes.put(DeviceSettings.OWNER, owner.toString());
        return NodeSpec.device(pos, type.kind(), attributes);
    }

    @Override
    protected ItemInteractionResult useItemOn(ItemStack stack, BlockState state, Level level, BlockPos pos,
            Player player, InteractionHand hand, BlockHitResult hit) {
        // The item an address credit costs; which one that is, only the server knows.
        if (type == DeviceType.REGISTRY && !level.isClientSide && !player.isShiftKeyDown()) {
            var service = NetworkService.current();
            if (service != null && service.isCreditItem(stack) && player instanceof ServerPlayer buyer) {
                service.buyCredit(buyer, stack, pos);
                return ItemInteractionResult.CONSUME;
            }
        }
        // Dye gives a device a colour of its own, shears take it off.
        if (stack.getItem() instanceof DyeItem || stack.is(Items.SHEARS)) {
            if (level.isClientSide) return ItemInteractionResult.SUCCESS;
            if (player instanceof ServerPlayer painter && level.getBlockEntity(pos) instanceof DeviceBlockEntity entity) {
                paint(painter, hand, stack, entity);
            }
            return ItemInteractionResult.CONSUME;
        }
        // As with containers, using a device opens it and sneaking places a block against it. The analyzer reads
        // devices, and masts are stacked onto a tower, so neither opens the screen.
        return stack.is(ModContent.TOWER_MAST.asItem()) && type == DeviceType.TOWER
                || stack.is(ModContent.NETWORK_ANALYZER) || stack.is(ModContent.CABLE_SPOOL)
                || stack.getItem() instanceof UpgradeItem
                ? ItemInteractionResult.SKIP_DEFAULT_BLOCK_INTERACTION
                : ItemInteractionResult.PASS_TO_DEFAULT_BLOCK_INTERACTION;
    }

    private void paint(ServerPlayer player, InteractionHand hand, ItemStack stack, DeviceBlockEntity entity) {
        var service = NetworkService.current();
        if (service == null || service.engine() == null) return;
        if (!Permissions.canManage(service, player, Positions.node(player.level(), entity.getBlockPos()))) {
            player.displayClientMessage(Component.translatable("gui.trunkline.device.accent_denied"), true);
            return;
        }
        int next = stack.getItem() instanceof DyeItem dye
                ? dye.getDyeColor().getTextureDiffuseColor() & 0xFFFFFF : Accent.NONE;
        if (entity.accent() == next) return;
        entity.setAccent(next);
        if (next == Accent.NONE) stack.hurtAndBreak(1, player, LivingEntity.getSlotForHand(hand));
        else stack.consume(1, player);
        player.level().playSound(null, entity.getBlockPos(),
                next == Accent.NONE ? SoundEvents.SHEEP_SHEAR : SoundEvents.DYE_USE, SoundSource.BLOCKS, 1, 1);
    }

    /** A protected device gives nobody but its owner any mining progress, machines included. */
    @Override
    protected float getDestroyProgress(BlockState state, Player player, BlockGetter level, BlockPos pos) {
        // Says why: without progress the block is never broken, so no later step could say it.
        return Protection.stops(player, level, pos) ? 0 : super.getDestroyProgress(state, player, level, pos);
    }

    /** Nor does an explosion take it. */
    @Override
    protected void onExplosionHit(BlockState state, Level level, BlockPos pos, Explosion explosion,
            BiConsumer<ItemStack, BlockPos> drops) {
        if (!Protection.on(level, pos)) super.onExplosionHit(state, level, pos, explosion, drops);
    }

    @Override
    protected InteractionResult useWithoutItem(BlockState state, Level level, BlockPos pos, Player player,
            BlockHitResult hit) {
        if (level.isClientSide) return InteractionResult.SUCCESS;
        var service = NetworkService.current();
        if (service != null && player instanceof ServerPlayer serverPlayer) service.openDevice(serverPlayer, pos);
        return InteractionResult.CONSUME;
    }

    @Override
    protected void onPlace(BlockState state, Level level, BlockPos pos, BlockState old, boolean moved) {
        if (old.is(this) || !(level instanceof ServerLevel server)) return;
        var service = NetworkService.current();
        if (service == null) return;
        service.blockPlaced(server, pos, this, null);
        if (type == DeviceType.RACK) service.racks().add(Positions.node(level, pos), null);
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
    public void setPlacedBy(Level level, BlockPos pos, BlockState state, LivingEntity placer, ItemStack stack) {
        if (!(level instanceof ServerLevel server)) return;
        placed(server, level, pos, placer, stack);
        DeviceNames.fromItem(level, pos, stack, placer);
    }

    private void placed(ServerLevel server, Level level, BlockPos pos, LivingEntity placer, ItemStack stack) {
        // A machine which is put down, blank or brought, takes over no faxes which an earlier one left here. Before
        // the claim, which starts the telephone again and would delete them.
        var network = NetworkService.current();
        if (network != null && type == DeviceType.FAX) {
            network.faxes().leftBehind(Positions.node(level, pos), true);
        }
        // A device which comes back keeps its owner, whoever or whatever places it.
        if (DeviceHooks.placed(level, pos, stack)) {
            var service = NetworkService.current();
            if (service != null && type == DeviceType.RACK
                    && level.getBlockEntity(pos) instanceof DeviceBlockEntity rack) {
                service.racks().add(Positions.node(level, pos), rack.owner());
            }
            return;
        }
        if (!(placer instanceof ServerPlayer player)) return;
        if (!(level.getBlockEntity(pos) instanceof DeviceBlockEntity entity)) return;
        entity.setOwner(player.getUUID());
        var service = NetworkService.current();
        if (service == null) return;
        service.blockPlaced(server, pos, this, player.getUUID());
        if (type == DeviceType.RACK) {
            var status = service.racks().add(Positions.node(level, pos), player.getUUID());
            if (!status.active()) {
                player.sendSystemMessage(Component.translatable("block.trunkline.server_rack.inactive", status.text()));
            }
        }
    }

    @Override
    protected void onRemove(BlockState state, Level level, BlockPos pos, BlockState replacement, boolean moved) {
        if (!replacement.is(this) && level instanceof ServerLevel server) {
            // Parked first: the network forgets the device below.
            DeviceHooks.removing(server, pos);
            var service = NetworkService.current();
            if (service != null) service.blockRemoved(server, pos);
        }
        super.onRemove(state, level, pos, replacement, moved);
    }
}
