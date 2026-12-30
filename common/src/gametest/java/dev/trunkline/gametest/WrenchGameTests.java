package dev.trunkline.gametest;

import static dev.trunkline.gametest.GameTests.EMPTY_STRUCTURE;

import dev.trunkline.mod.ModContent;
import dev.trunkline.mod.block.AccessPointBlock;
import dev.trunkline.mod.block.FacingDeviceBlock;
import dev.trunkline.mod.block.PhoneBlock;
import dev.trunkline.mod.locker.LockerBlockEntity;
import dev.trunkline.mod.device.DevicePointer;
import dev.trunkline.mod.device.Wrenches;
import dev.trunkline.mod.gui.screen.ScreenAction;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Another mod's wrench on our blocks. The test-only wrench is a disc fragment, which these tests' data adds to
 * {@code c:wrenches}, and so to {@code trunkline:wrenches} through its optional entry.
 */
public final class WrenchGameTests {
    /** Where each loader's test entry refuses its block break event, as a claim mod would. Absolute positions. */
    public static final Set<BlockPos> PROTECTED = ConcurrentHashMap.newKeySet();

    private static final BlockPos AT = new BlockPos(2, 2, 2);

    @GameTest(template = EMPTY_STRUCTURE)
    public void onlyAWrenchInTheMainHandOfABuilderActs(GameTestHelper helper) {
        var player = builder(helper, "handy");
        try {
            helper.setBlock(AT, ModContent.PHONE);
            var before = helper.getBlockState(AT);
            player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.STICK));
            helper.assertTrue(use(helper, player, AT, InteractionHand.MAIN_HAND) == InteractionResult.PASS, "a stick");

            player.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY);
            player.setItemInHand(InteractionHand.OFF_HAND, wrench());
            helper.assertTrue(use(helper, player, AT, InteractionHand.OFF_HAND) == InteractionResult.PASS, "off hand");

            player.setItemInHand(InteractionHand.MAIN_HAND, wrench());
            player.setGameMode(GameType.ADVENTURE);
            helper.assertTrue(use(helper, player, AT, InteractionHand.MAIN_HAND) == InteractionResult.PASS,
                    "adventure mode");
            player.setGameMode(GameType.SPECTATOR);
            helper.assertTrue(use(helper, player, AT, InteractionHand.MAIN_HAND) == InteractionResult.PASS,
                    "spectator");
            helper.assertTrue(helper.getBlockState(AT) == before, "something turned");

            player.setGameMode(GameType.SURVIVAL);
            helper.setBlock(AT, Blocks.STONE);
            player.setShiftKeyDown(true);
            helper.assertTrue(use(helper, player, AT, InteractionHand.MAIN_HAND) == InteractionResult.PASS,
                    "a block which is not ours");
        } finally {
            player.leave();
        }
        Network.clear(helper, AT);
        helper.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void theWrenchTurnsWhatHasADirection(GameTestHelper helper) {
        var cable = AT.west();
        var wall = AT.north();
        var floor = AT.below();
        var player = builder(helper, "turner");
        try {
            player.setItemInHand(InteractionHand.MAIN_HAND, wrench());
            helper.setBlock(cable, ModContent.COPPER_CABLE);
            helper.setBlock(AT, ModContent.PHONE);
            var shape = helper.getBlockState(cable);
            helper.assertTrue(use(helper, player, AT, InteractionHand.MAIN_HAND) == InteractionResult.CONSUME, "phone");
            helper.assertTrue(helper.getBlockState(AT).getValue(PhoneBlock.FACING) == Direction.EAST, "not turned");
            helper.assertTrue(helper.getBlockState(cable) == shape && Network.node(helper, AT) != null,
                    "the cable or the node was lost by turning");
            // A cable used without sneaking is left to the game.
            helper.assertTrue(use(helper, player, cable, InteractionHand.MAIN_HAND) == InteractionResult.PASS, "cable");

            // Handled, so that no screen opens.
            helper.setBlock(AT, ModContent.ROUTER);
            helper.assertTrue(use(helper, player, AT, InteractionHand.MAIN_HAND) == InteractionResult.CONSUME
                    && helper.getBlockState(AT).getValue(FacingDeviceBlock.FACING) == Direction.EAST, "router");

            helper.setBlock(AT, ModContent.ACCESS_POINT);
            for (int turn = 0; turn < 3; turn++) {
                helper.assertTrue(use(helper, player, AT, InteractionHand.MAIN_HAND) == InteractionResult.CONSUME, "ap");
                helper.assertTrue(helper.getBlockState(AT).getValue(AccessPointBlock.FACE) == Direction.DOWN,
                        "left the floor before it had turned around");
            }
            use(helper, player, AT, InteractionHand.MAIN_HAND);
            helper.assertTrue(helper.getBlockState(AT).getValue(AccessPointBlock.FACE) == Direction.WEST
                    || helper.getBlockState(AT).getValue(AccessPointBlock.FACE) == Direction.DOWN,
                    "the access point went to a side with nothing to hold it");
            helper.setBlock(cable, Blocks.AIR);
            helper.setBlock(AT, ModContent.ACCESS_POINT);
            helper.setBlock(floor, Blocks.STONE);
            helper.setBlock(wall, Blocks.STONE);
            for (int turn = 0; turn < 4; turn++) use(helper, player, AT, InteractionHand.MAIN_HAND);
            helper.assertTrue(helper.getBlockState(AT).getValue(AccessPointBlock.FACE) == Direction.NORTH, "to wall");
            use(helper, player, AT, InteractionHand.MAIN_HAND);
            helper.assertTrue(helper.getBlockState(AT).getValue(AccessPointBlock.FACE) == Direction.DOWN, "back");
        } finally {
            player.leave();
        }
        Network.clear(helper, AT, cable, wall, floor);
        helper.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void sneakingPicksADeviceUpWithItsState(GameTestHelper helper) {
        var player = builder(helper, "fitter");
        var screens = Network.service(helper).screens();
        try {
            Devices.place(helper, AT, ModContent.ROUTER, player);
            var at = helper.absolutePos(AT);
            var view = screens.open(player, at);
            helper.assertTrue(screens.act(player, at, view.revision(),
                    new ScreenAction.SetPassword("hunter22")).ok(), "password");
            screens.close(player);
            player.setItemInHand(InteractionHand.MAIN_HAND, wrench());
            player.setShiftKeyDown(true);
            helper.assertTrue(use(helper, player, AT, InteractionHand.MAIN_HAND) == InteractionResult.CONSUME, "used");
            helper.assertTrue(helper.getBlockState(AT).isAir() && Network.node(helper, AT) == null, "still there");
            var got = find(player, ModContent.ROUTER);
            helper.assertTrue(got.getCount() == 1 && got.has(DevicePointer.TYPE), "no configured router: " + got);
            helper.assertTrue(dropped(helper, AT) == 0, "it also dropped");
        } finally {
            player.leave();
        }
        Network.clear(helper, AT);
        helper.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void pickingUpFillsTheInventoryOrDropsAtThePlace(GameTestHelper helper) {
        var player = builder(helper, "carrier");
        try {
            player.setItemInHand(InteractionHand.MAIN_HAND, wrench());
            player.setShiftKeyDown(true);
            helper.setBlock(AT, ModContent.COPPER_CABLE);
            use(helper, player, AT, InteractionHand.MAIN_HAND);
            helper.assertTrue(helper.getBlockState(AT).isAir() && Network.node(helper, AT) == null, "cable still there");
            helper.assertTrue(player.getInventory().countItem(ModContent.COPPER_CABLE.asItem()) == 1, "no cable");

            // Creative mode gets nothing for a plain block, as when mining.
            player.setGameMode(GameType.CREATIVE);
            helper.setBlock(AT, ModContent.TOWER_MAST);
            use(helper, player, AT, InteractionHand.MAIN_HAND);
            helper.assertTrue(helper.getBlockState(AT).isAir()
                    && player.getInventory().countItem(ModContent.TOWER_MAST.asItem()) == 0 && dropped(helper, AT) == 0,
                    "creative mast");

            player.setGameMode(GameType.SURVIVAL);
            var items = player.getInventory().items;
            for (int i = 0; i < items.size(); i++) {
                if (i != player.getInventory().selected) items.set(i, new ItemStack(Items.STONE, 64));
            }
            helper.setBlock(AT, ModContent.TOWER_MAST);
            use(helper, player, AT, InteractionHand.MAIN_HAND);
            helper.assertTrue(helper.getBlockState(AT).isAir() && dropped(helper, AT) == 1, "not dropped at the place");
        } finally {
            discardItems(helper, AT);
            player.leave();
        }
        Network.clear(helper, AT);
        helper.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void guardsAndProtectionRefuseThePickUp(GameTestHelper helper) {
        var owner = builder(helper, "keeper");
        var other = builder(helper, "stranger");
        var at = helper.absolutePos(AT);
        try {
            helper.setBlock(AT, ModContent.LOCKER);
            var locker = (LockerBlockEntity) helper.getLevel().getBlockEntity(at);
            locker.setOwner(owner.getUUID());
            var before = helper.getBlockState(AT);
            other.setItemInHand(InteractionHand.MAIN_HAND, wrench());
            helper.assertTrue(use(helper, other, AT, InteractionHand.MAIN_HAND) == InteractionResult.CONSUME, "turn");
            other.setShiftKeyDown(true);
            helper.assertTrue(use(helper, other, AT, InteractionHand.MAIN_HAND) == InteractionResult.CONSUME, "take");
            helper.assertTrue(helper.getBlockState(AT) == before, "a stranger moved the locker");

            owner.setItemInHand(InteractionHand.MAIN_HAND, wrench());
            owner.setShiftKeyDown(true);
            PROTECTED.add(at);
            helper.assertTrue(use(helper, owner, AT, InteractionHand.MAIN_HAND) == InteractionResult.CONSUME, "claim");
            helper.assertTrue(helper.getBlockState(AT) == before && dropped(helper, AT) == 0
                    && owner.getInventory().countItem(ModContent.LOCKER.asItem()) == 0,
                    "the protection refused and it was still taken");
            PROTECTED.remove(at);
            use(helper, owner, AT, InteractionHand.MAIN_HAND);
            helper.assertTrue(helper.getBlockState(AT).isAir()
                    && owner.getInventory().countItem(ModContent.LOCKER.asItem()) == 1, "owner");
        } finally {
            PROTECTED.remove(at);
            owner.leave();
            other.leave();
        }
        Network.clear(helper, AT, AT.south());
        helper.succeed();
    }

    /** A player in survival mode: the test server's own game mode is creative. */
    private static Players.Recorder builder(GameTestHelper helper, String name) {
        var player = Players.join(helper, name, new BlockPos(2, 2, 4));
        player.setGameMode(GameType.SURVIVAL);
        return player;
    }

    private static ItemStack wrench() {
        return new ItemStack(Items.DISC_FRAGMENT_5);
    }

    private static InteractionResult use(GameTestHelper helper, Players.Recorder player, BlockPos relative,
            InteractionHand hand) {
        var at = helper.absolutePos(relative);
        return Wrenches.use(player, helper.getLevel(), hand,
                new BlockHitResult(Vec3.atCenterOf(at), Direction.UP, at, false));
    }

    private static ItemStack find(Players.Recorder player, Block block) {
        return player.getInventory().items.stream().filter(stack -> stack.is(block.asItem())).findFirst()
                .orElse(ItemStack.EMPTY);
    }

    private static int dropped(GameTestHelper helper, BlockPos relative) {
        return helper.getLevel()
                .getEntitiesOfClass(ItemEntity.class, new AABB(helper.absolutePos(relative)).inflate(0.5)).size();
    }

    private static void discardItems(GameTestHelper helper, BlockPos relative) {
        helper.getLevel().getEntitiesOfClass(ItemEntity.class, new AABB(helper.absolutePos(relative)).inflate(1))
                .forEach(ItemEntity::discard);
    }
}
