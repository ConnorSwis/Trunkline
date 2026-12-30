package dev.trunkline.mod.device;

import dev.trunkline.mod.block.AccessPointBlock;
import dev.trunkline.mod.block.CableBlock;
import dev.trunkline.mod.block.DeviceBlock;
import dev.trunkline.mod.block.PatchCableBlock;
import dev.trunkline.mod.block.PhoneBlock;
import dev.trunkline.mod.block.TowerMastBlock;
import dev.trunkline.mod.lamp.SignalLampBlock;
import dev.trunkline.platform.Platform;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.TagKey;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.HorizontalDirectionalBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.gameevent.GameEvent;
import net.minecraft.world.phys.BlockHitResult;

/**
 * Another mod's wrench used on a block of ours (internet contract section 14). Both loaders call {@link #use} from
 * their block-use event, on the client and on the server, before the block's or the item's own action.
 *
 * <p>Use turns a device which has a direction; on one which has none the click does nothing (no screen opens).
 * Sneak and use picks a device, cable or mast up, with its state. A cable or mast used without sneaking is left to
 * the game. Which items are wrenches is the item tag {@link #TAG}.
 *
 * <p>Owner: wrench.
 */
public final class Wrenches {
    public static final TagKey<Item> TAG = TagKey.create(Registries.ITEM,
            ResourceLocation.fromNamespaceAndPath("trunkline", "wrenches"));

    /** The order in which an access point's sides are tried: the floor, the four walls, the ceiling. */
    private static final Direction[] SIDES = { Direction.DOWN, Direction.NORTH, Direction.EAST, Direction.SOUTH,
            Direction.WEST, Direction.UP };

    private Wrenches() {
    }

    /**
     * {@link InteractionResult#PASS} leaves the click to the game; anything else means it was handled here and
     * nothing further happens with it. Changes are made on the server only. The client answers
     * {@link InteractionResult#SUCCESS}, the only answer for which Fabric still tells the server about the click.
     */
    public static InteractionResult use(Player player, Level level, InteractionHand hand, BlockHitResult hit) {
        // The same hook serves dye and shears on cables, which also act when sneaking.
        var dyed = CableDyes.use(player, level, hand, hit);
        if (dyed != InteractionResult.PASS) return dyed;
        if (hand != InteractionHand.MAIN_HAND || player.isSpectator() || !player.mayBuild()
                || !player.getItemInHand(hand).is(TAG)) {
            return InteractionResult.PASS;
        }
        var pos = hit.getBlockPos();
        var state = level.getBlockState(pos);
        var block = state.getBlock();
        boolean device = block instanceof DeviceBlock || block instanceof SignalLampBlock;
        boolean wire = block instanceof CableBlock || block instanceof PatchCableBlock
                || block instanceof TowerMastBlock;
        boolean sneaking = player.isSecondaryUseActive();
        if (!device && !(wire && sneaking)) return InteractionResult.PASS;
        if (level.isClientSide) return InteractionResult.SUCCESS;
        if (player instanceof ServerPlayer server && level instanceof ServerLevel world && world.mayInteract(player, pos)
                && allowed(server, world, pos, state)) {
            if (sneaking) pickUp(server, world, pos, state);
            else turn(server, world, pos, state);
        }
        return InteractionResult.CONSUME;
    }

    /**
     * The guard of breaking: the locker give no mining progress to anybody but their owner and
     * operators, and creative mode passes it, as it does when mining.
     */
    private static boolean allowed(ServerPlayer player, ServerLevel level, BlockPos pos, BlockState state) {
        if (Protection.stops(player, level, pos) || CableGuard.stopsBreak(player, level, pos)) return false;
        if (player.isCreative() || state.getDestroyProgress(player, level, pos) > 0) return true;
        player.displayClientMessage(Component.translatable("gui.trunkline.locker.msg.denied"), true);
        return false;
    }

    // ---- turning ----

    private static void turn(ServerPlayer player, ServerLevel level, BlockPos pos, BlockState state) {
        var turned = turned(level, pos, state);
        if (turned == null || CableGuard.stopsJoin(player, level, pos, turned)) return;
        level.setBlock(pos, turned, Block.UPDATE_ALL);
        if (state.isSignalSource()) {
            // It also powers the block it is mounted on, which was one block and is now another.
            for (var side : new BlockState[] { state, turned }) {
                var behind = pos.relative(side.getValue(HorizontalDirectionalBlock.FACING).getOpposite());
                level.updateNeighborsAt(behind, state.getBlock());
            }
        }
        level.playSound(null, pos, SoundEvents.ITEM_FRAME_ROTATE_ITEM, SoundSource.BLOCKS, 1, 1);
        level.gameEvent(player, GameEvent.BLOCK_CHANGE, pos);
    }

    /**
     * The state after one turn, or null where there is nothing to turn to. A device which is mounted on a side (the
     * access point) only goes to a side which has something to hold it. Cables work out their
     * leads from their neighbours, so they follow by themselves.
     */
    private static BlockState turned(ServerLevel level, BlockPos pos, BlockState state) {
        if (state.getBlock() instanceof SignalLampBlock) {
            var current = state.getValue(SignalLampBlock.FACE);
            int at = 0;
            while (SIDES[at] != current) at++;
            for (int i = 1; i < SIDES.length; i++) {
                var side = SIDES[(at + i) % SIDES.length];
                if (holds(level, pos, side)) return state.setValue(SignalLampBlock.FACE, side);
            }
            return null;
        }
        if (state.getBlock() instanceof AccessPointBlock) {
            var current = state.getValue(AccessPointBlock.FACE);
            // The tabletop router turns through its four facings before it goes to a wall.
            var front = state.getValue(HorizontalDirectionalBlock.FACING);
            if (current == Direction.DOWN && front.getClockWise() != Direction.NORTH) {
                return state.setValue(HorizontalDirectionalBlock.FACING, front.getClockWise());
            }
            int at = 0;
            while (SIDES[at] != current) at++;
            for (int i = 1; i < SIDES.length; i++) {
                var side = SIDES[(at + i) % SIDES.length];
                if (holds(level, pos, side)) {
                    return state.setValue(AccessPointBlock.FACE, side)
                            .setValue(HorizontalDirectionalBlock.FACING, Direction.NORTH);
                }
            }
            return current == Direction.DOWN
                    ? state.setValue(HorizontalDirectionalBlock.FACING, Direction.NORTH) : null;
        }
        // A telephone on a wall goes round to the next side which has a wall behind it.
        if (state.getBlock() instanceof PhoneBlock && state.getValue(PhoneBlock.WALL)) {
            var side = state.getValue(PhoneBlock.FACING).getClockWise();
            for (; side != state.getValue(PhoneBlock.FACING); side = side.getClockWise()) {
                if (holds(level, pos, side.getOpposite())) return state.setValue(PhoneBlock.FACING, side);
            }
            return null;
        }
        if (!state.hasProperty(HorizontalDirectionalBlock.FACING)) return null;
        var facing = state.getValue(HorizontalDirectionalBlock.FACING);
        return state.setValue(HorizontalDirectionalBlock.FACING, facing.getClockWise());
    }

    private static boolean holds(ServerLevel level, BlockPos pos, Direction side) {
        return Block.canSupportCenter(level, pos.relative(side), side.getOpposite());
    }

    // ---- picking up ----

    private static void pickUp(ServerPlayer player, ServerLevel level, BlockPos pos, BlockState state) {
        // Claim and protection mods, and the vault-full guard, answer as they would for mining.
        if (!Platform.get().mayBreak(player, pos)) return;
        // Whoever heard the event may have changed the block.
        if (!level.getBlockState(pos).is(state.getBlock())) return;
        var now = level.getBlockState(pos);
        var entity = level.getBlockEntity(pos);
        // Of patch cable in several pieces, the one looked at.
        if (now.getBlock() instanceof PatchCableBlock patch && PatchCableBlock.count(now) > 1) {
            var side = PatchCableBlock.aimed(player, level, pos, now);
            level.setBlock(pos, PatchCableBlock.without(now, side), Block.UPDATE_ALL);
            if (!player.isCreative()) give(player, level, pos, new ItemStack(patch));
            return;
        }
        // Removed first: the block parks its state and gives up its slots on the way out, and the drop is then
        // worked out from the parked record, as when mining. A device which could not be parked drops plain.
        if (!level.destroyBlock(pos, false, player)) return;
        for (var stack : Block.getDrops(now, level, pos, entity, player, player.getMainHandItem())) {
            // As when mining: creative mode gets configured devices, and nothing for plain blocks.
            if (player.isCreative() && !stack.has(DevicePointer.TYPE)) continue;
            give(player, level, pos, stack);
        }
    }

    /**
     * Into the inventory, or as an item where the block was. Not {@code Block.popResource}, which a game rule can
     * turn off, and never {@code Inventory.add} without room, which in creative mode makes the stack vanish.
     */
    private static void give(ServerPlayer player, ServerLevel level, BlockPos pos, ItemStack stack) {
        var inventory = player.getInventory();
        if (inventory.getSlotWithRemainingSpace(stack) >= 0 || inventory.getFreeSlot() >= 0) inventory.add(stack);
        if (!stack.isEmpty()) {
            level.addFreshEntity(new ItemEntity(level, pos.getX() + 0.5, pos.getY() + 0.25, pos.getZ() + 0.5, stack));
        }
    }
}
