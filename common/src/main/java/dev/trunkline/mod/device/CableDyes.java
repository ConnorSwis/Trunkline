package dev.trunkline.mod.device;

import dev.trunkline.mod.block.CableBlock;
import dev.trunkline.mod.block.CableColour;
import dev.trunkline.mod.block.PatchCableBlock;
import dev.trunkline.mod.block.PatchShapes;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.DyeItem;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;

/**
 * Dye on a cable colours its jacket and shears take the colour off; sneaking, a dye colours the whole connected
 * run of the colour clicked. This runs before the game's own handling, which would not show a sneaking click to
 * the block.
 */
public final class CableDyes {
    /** The longest run one click colours. */
    public static final int MAX_RUN = 64;
    /** Blocks of a run coloured by one dye. */
    public static final int PER_DYE = 8;

    private CableDyes() {
    }

    public static InteractionResult use(Player player, Level level, InteractionHand hand, BlockHitResult hit) {
        var stack = player.getItemInHand(hand);
        boolean shears = stack.is(Items.SHEARS);
        if (!shears && !(stack.getItem() instanceof DyeItem) || player.isSpectator() || !player.mayBuild()) {
            return InteractionResult.PASS;
        }
        var pos = hit.getBlockPos();
        var state = level.getBlockState(pos);
        if (!isCable(state)) return InteractionResult.PASS;
        var colour = shears ? CableColour.NONE : CableColour.of(((DyeItem) stack.getItem()).getDyeColor());
        var old = CableColour.of(state);
        if (old == colour) return InteractionResult.PASS;
        if (level.isClientSide) return InteractionResult.SUCCESS;
        if (!(level instanceof ServerLevel world) || !world.mayInteract(player, pos)) return InteractionResult.CONSUME;

        // Somebody else's protected cable keeps its colour, and nothing is dyed so that it joins one.
        if (CableGuard.stopsJoin(player, level, pos, coloured(world, pos, colour))) return InteractionResult.CONSUME;
        boolean free = player.hasInfiniteMaterials();
        int limit = shears || !player.isSecondaryUseActive() ? 1
                : free ? MAX_RUN : Math.min(MAX_RUN, stack.getCount() * PER_DYE);
        var run = run(world, player, pos, limit);
        int painted = 0;
        for (var at : run) {
            if (painted > 0 && CableGuard.stopsJoin(player, level, at, coloured(world, at, colour))) continue;
            paint(world, at, colour);
            painted++;
        }
        world.playSound(null, pos, shears ? SoundEvents.SHEEP_SHEAR : SoundEvents.DYE_USE, SoundSource.BLOCKS, 1, 1);
        if (shears) {
            stack.hurtAndBreak(1, player, LivingEntity.getSlotForHand(hand));
            player.displayClientMessage(Component.translatable("block.trunkline.cable.colour_removed"), true);
        } else {
            stack.consume((painted + PER_DYE - 1) / PER_DYE, player);
            player.displayClientMessage(Component.translatable("block.trunkline.cable.dyed",
                    Component.translatable("color.minecraft." + colour.getSerializedName()), painted), true);
        }
        return InteractionResult.CONSUME;
    }

    private static boolean isCable(BlockState state) {
        return state.getBlock() instanceof CableBlock || state.getBlock() instanceof PatchCableBlock;
    }

    /** Copper and patch cable are one medium. */
    private static boolean fibre(BlockState state) {
        return state.getBlock() instanceof CableBlock cable && cable.medium() == dev.trunkline.core.graph.Medium.FIBER;
    }

    /** The cables of the same medium and colour linked to the first, nearest first, at most {@code limit}. */
    private static List<BlockPos> run(ServerLevel level, Player player, BlockPos first, int limit) {
        var from = level.getBlockState(first);
        var colour = CableColour.of(from);
        var out = new ArrayList<BlockPos>();
        var seen = new HashSet<BlockPos>();
        var queue = new ArrayDeque<BlockPos>();
        seen.add(first);
        queue.add(first);
        while (!queue.isEmpty() && out.size() < limit) {
            var at = queue.poll();
            out.add(at);
            // Along the links, which for patch cable is along the surfaces.
            for (var link : PatchShapes.links(level, at, level.getBlockState(at))) {
                var other = link.other().pos();
                var next = new BlockPos(other.x(), other.y(), other.z());
                if (!level.isLoaded(next) || seen.contains(next)) continue;
                var state = level.getBlockState(next);
                if (!isCable(state) || fibre(state) != fibre(from) || CableColour.of(state) != colour
                        || !level.mayInteract(player, next)) {
                    continue;
                }
                seen.add(next);
                queue.add(next);
            }
        }
        return out;
    }

    private static BlockState coloured(ServerLevel level, BlockPos pos, CableColour colour) {
        var state = level.getBlockState(pos).setValue(CableColour.PROPERTY, colour);
        return state.getBlock() instanceof CableBlock cable ? cable.shaped(state, level, pos) : state;
    }

    /** Sets the colour and lets both sides of every link look again. */
    public static void paint(ServerLevel level, BlockPos pos, CableColour colour) {
        level.setBlock(pos, coloured(level, pos, colour), Block.UPDATE_ALL);
    }
}
