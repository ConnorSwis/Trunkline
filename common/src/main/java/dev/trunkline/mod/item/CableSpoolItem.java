package dev.trunkline.mod.item;

import dev.trunkline.mod.ModContent;
import dev.trunkline.mod.block.DeviceBlock;
import dev.trunkline.mod.device.CableGuard;
import dev.trunkline.mod.net.NetworkService;
import dev.trunkline.mod.net.Positions;
import dev.trunkline.mod.block.NetworkBlock;
import dev.trunkline.platform.Platform;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.Level;

/**
 * Lays fibre cable along a route: click where it starts (a device or a cable), then click along the way or at the
 * end. Each click places real cable blocks, taken from the player's inventory, from the last point to the clicked
 * one, and stops at the first thing in the way. Only loaded places the player may build in.
 */
public final class CableSpoolItem extends Item {
    /** The most blocks one click lays. */
    public static final int MAX_PER_CLICK = 64;

    private static final String X = "trunklineSpoolX";
    private static final String Y = "trunklineSpoolY";
    private static final String Z = "trunklineSpoolZ";
    private static final String WORLD = "trunklineSpoolWorld";

    public CableSpoolItem(Properties properties) {
        super(properties);
    }

    @Override
    public void appendHoverText(ItemStack stack, TooltipContext context, List<Component> lines, TooltipFlag flag) {
        TooltipItems.describe(this, lines);
    }

    @Override
    public InteractionResult useOn(UseOnContext context) {
        var level = context.getLevel();
        if (level.isClientSide || !(context.getPlayer() instanceof ServerPlayer player)
                || !(level instanceof ServerLevel server)) {
            return InteractionResult.SUCCESS;
        }
        var stack = context.getItemInHand();
        var clicked = context.getClickedPos();
        var state = level.getBlockState(clicked);
        boolean network = state.getBlock() instanceof NetworkBlock || state.getBlock() instanceof DeviceBlock;
        var from = start(stack, level);
        if (from == null) {
            if (network) {
                store(stack, level, clicked);
                say(player, "started", ChatFormatting.AQUA);
            } else {
                say(player, "start", ChatFormatting.YELLOW);
            }
            return InteractionResult.CONSUME;
        }
        // At a device or cable the route ends; on anything else the cable goes against the clicked side.
        var to = network || state.canBeReplaced() ? clicked : clicked.relative(context.getClickedFace());
        lay(server, player, stack, from, to, network);
        return InteractionResult.CONSUME;
    }

    @Override
    public InteractionResultHolder<ItemStack> use(Level level, Player user, InteractionHand hand) {
        var stack = user.getItemInHand(hand);
        if (!user.isShiftKeyDown() || start(stack, level) == null) return InteractionResultHolder.pass(stack);
        if (user instanceof ServerPlayer player) {
            store(stack, level, null);
            say(player, "cleared", ChatFormatting.YELLOW);
        }
        return InteractionResultHolder.success(stack);
    }

    /**
     * The places between {@code from} and {@code to}, each beside the one before, {@code from} excluded. Going up
     * it climbs first and going down it drops last, so that a route over a step does not run into it.
     */
    static List<BlockPos> route(BlockPos from, BlockPos to, int limit) {
        int dx = to.getX() - from.getX();
        int dy = to.getY() - from.getY();
        int dz = to.getZ() - from.getZ();
        var x = dx > 0 ? Direction.EAST : Direction.WEST;
        var y = dy > 0 ? Direction.UP : Direction.DOWN;
        var z = dz > 0 ? Direction.SOUTH : Direction.NORTH;
        var legs = new ArrayList<Direction>();
        var counts = new ArrayList<Integer>();
        if (dy > 0) {
            legs.add(y);
            counts.add(dy);
        }
        boolean xFirst = Math.abs(dx) >= Math.abs(dz);
        legs.add(xFirst ? x : z);
        counts.add(Math.abs(xFirst ? dx : dz));
        legs.add(xFirst ? z : x);
        counts.add(Math.abs(xFirst ? dz : dx));
        if (dy < 0) {
            legs.add(y);
            counts.add(-dy);
        }
        var out = new ArrayList<BlockPos>();
        var at = from;
        for (int leg = 0; leg < legs.size(); leg++) {
            for (int i = 0; i < counts.get(leg) && out.size() < limit; i++) {
                at = at.relative(legs.get(leg));
                out.add(at);
            }
        }
        return out;
    }

    private void lay(ServerLevel level, ServerPlayer player, ItemStack spool, BlockPos from, BlockPos to,
            boolean atNetwork) {
        // The route goes on in the colour of the cable it starts at.
        var cable = ModContent.FIBER_CABLE.defaultBlockState().setValue(dev.trunkline.mod.block.CableColour.PROPERTY,
                dev.trunkline.mod.block.CableColour.of(level.getBlockState(from)));
        var path = route(from, to, MAX_PER_CLICK + 1);
        var last = from;
        int placed = 0;
        String stopped = null;
        for (var pos : path) {
            // The device or cable the route ends at.
            if (atNetwork && pos.equals(to)) {
                last = pos;
                break;
            }
            if (!level.isLoaded(pos) || level.isOutsideBuildHeight(pos)) {
                stopped = "unloaded";
                break;
            }
            var there = level.getBlockState(pos);
            if (there.is(ModContent.FIBER_CABLE)) {
                last = pos;
                continue;
            }
            if (placed == MAX_PER_CLICK) {
                stopped = "too_far";
                break;
            }
            if (!there.canBeReplaced() || !there.getFluidState().isEmpty()) {
                stopped = "blocked";
                break;
            }
            if (!level.mayInteract(player, pos) || !player.mayUseItemAt(pos, Direction.UP, spool)) {
                stopped = "protected";
                break;
            }
            int slot = cableSlot(player);
            if (slot < 0 && !player.hasInfiniteMaterials()) {
                stopped = "out";
                break;
            }
            if (CableGuard.stopsJoin(player, level, pos, cable)) {
                stopped = "foreign";
                break;
            }
            if (!Platform.get().place(player, pos, cable)) {
                stopped = "protected";
                break;
            }
            NetworkService.current().engine().setCableOwner(Positions.node(level, pos), player.getUUID().toString());
            if (!player.hasInfiniteMaterials()) player.getInventory().removeItem(slot, 1);
            placed++;
            last = pos;
        }
        if (placed > 0) {
            var sound = cable.getSoundType();
            level.playSound(null, last, sound.getPlaceSound(), SoundSource.BLOCKS, sound.getVolume(), sound.getPitch());
        }
        // The route goes on from where it got to; once it has reached a device or cable it is finished.
        boolean finished = stopped == null && atNetwork;
        store(spool, level, finished ? null : last);
        if (stopped == null) {
            say(player, finished ? "finished" : "placed", ChatFormatting.GREEN, placed);
        } else {
            say(player, stopped, ChatFormatting.YELLOW, placed);
        }
    }

    private static int cableSlot(ServerPlayer player) {
        var inventory = player.getInventory();
        for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
            if (inventory.getItem(slot).is(ModContent.FIBER_CABLE.asItem())) return slot;
        }
        return -1;
    }

    private static BlockPos start(ItemStack stack, Level level) {
        var tag = stack.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY).copyTag();
        if (!tag.getString(WORLD).equals(level.dimension().location().toString())) return null;
        return new BlockPos(tag.getInt(X), tag.getInt(Y), tag.getInt(Z));
    }

    private static void store(ItemStack stack, Level level, BlockPos pos) {
        if (pos == null) {
            stack.remove(DataComponents.CUSTOM_DATA);
            return;
        }
        var tag = new CompoundTag();
        tag.putString(WORLD, level.dimension().location().toString());
        tag.putInt(X, pos.getX());
        tag.putInt(Y, pos.getY());
        tag.putInt(Z, pos.getZ());
        stack.set(DataComponents.CUSTOM_DATA, CustomData.of(tag));
    }

    private static void say(ServerPlayer player, String key, ChatFormatting colour, Object... args) {
        player.displayClientMessage(Component.translatable("item.trunkline.cable_spool." + key, args)
                .withStyle(colour), true);
    }
}
