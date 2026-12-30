package dev.trunkline.gametest;

import static dev.trunkline.gametest.GameTests.EMPTY_STRUCTURE;

import dev.trunkline.mod.ModContent;
import dev.trunkline.mod.locker.LockerBlockEntity;
import dev.trunkline.mod.device.DevicePointer;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

/**
 * NeoForge only: a claim or protection mod cancels the placement event after the block is there and the game takes
 * the block out again. The device item which was handed back still holds its device.
 */
public final class CancelledPlacementGameTests {
    /** Placements at these positions are refused; NeoForge's GameTest entry listens. */
    public static final Set<BlockPos> REFUSED = ConcurrentHashMap.newKeySet();

    private static final BlockPos FIRST = new BlockPos(1, 2, 1);
    private static final BlockPos SECOND = new BlockPos(4, 2, 1);
    private static final BlockPos THIRD = new BlockPos(4, 2, 4);

    private static void place(GameTestHelper helper, ServerPlayer player, BlockPos pos, ItemStack stack) {
        var floor = pos.below();
        helper.setBlock(floor, Blocks.STONE);
        player.setItemInHand(InteractionHand.MAIN_HAND, stack);
        var at = helper.absolutePos(floor);
        stack.useOn(new UseOnContext(player, InteractionHand.MAIN_HAND,
                new BlockHitResult(Vec3.atCenterOf(at), Direction.UP, at, false)));
    }

    private static ItemStack destroy(GameTestHelper helper, ServerPlayer player, BlockPos pos) {
        player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.DIAMOND_PICKAXE));
        player.gameMode.destroyBlock(helper.absolutePos(pos));
        var drops = helper.getLevel().getEntitiesOfClass(ItemEntity.class,
                new AABB(helper.absolutePos(pos)).inflate(1.5));
        helper.assertTrue(drops.size() == 1, "one item expected, found " + drops);
        var stack = drops.getFirst().getItem().copy();
        drops.getFirst().discard();
        return stack;
    }

    /** Places the item where it is refused, checks what is left, and returns the item still in the hand. */
    private static ItemStack refused(GameTestHelper helper, ServerPlayer player, ItemStack item) {
        var pointer = item.get(DevicePointer.TYPE);
        var at = helper.absolutePos(SECOND);
        REFUSED.add(at);
        try {
            place(helper, player, SECOND, item);
        } finally {
            REFUSED.remove(at);
        }
        helper.assertTrue(helper.getBlockState(SECOND).isAir(), "the placement was not refused");
        var held = player.getMainHandItem();
        helper.assertTrue(held.getCount() == 1 && pointer.equals(held.get(DevicePointer.TYPE)), "handed back " + held);
        var spilled = helper.getLevel().getEntitiesOfClass(ItemEntity.class, new AABB(at).inflate(1.5));
        helper.assertTrue(spilled.isEmpty(), "things fell out: " + spilled);
        return held;
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void aRefusedPlacementKeepsTheDevice(GameTestHelper helper) {
        var player = Players.join(helper, "refused", new BlockPos(3, 2, 6));
        player.setGameMode(GameType.SURVIVAL);
        try {
            place(helper, player, FIRST, new ItemStack(ModContent.ROUTER));
            Network.engine(helper).router(Network.pos(helper, FIRST)).setName("home");
            var item = refused(helper, player, destroy(helper, player, FIRST));
            place(helper, player, THIRD, item);
            helper.assertTrue(Network.engine(helper).router(Network.pos(helper, THIRD)).name().equals("home"),
                    "a blank router");
        } finally {
            player.leave();
        }
        Network.clear(helper, THIRD);
        helper.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void aRefusedPlacementKeepsWhatIsInside(GameTestHelper helper) {
        var player = Players.join(helper, "keeper", new BlockPos(3, 2, 6));
        player.setGameMode(GameType.SURVIVAL);
        try {
            place(helper, player, FIRST, new ItemStack(ModContent.LOCKER));
            ((LockerBlockEntity) helper.getLevel().getBlockEntity(helper.absolutePos(FIRST)))
                    .contents().rows.set(0, new ItemStack(Items.DIAMOND, 3));
            var item = refused(helper, player, destroy(helper, player, FIRST));
            place(helper, player, THIRD, item);
            var box = (LockerBlockEntity) helper.getLevel().getBlockEntity(helper.absolutePos(THIRD));
            helper.assertTrue(box.contents().count(0) == 3, "the goods are gone: " + box.contents().count(0));
            box.contents().clear();
        } finally {
            player.leave();
        }
        Network.clear(helper, THIRD);
        helper.succeed();
    }
}
