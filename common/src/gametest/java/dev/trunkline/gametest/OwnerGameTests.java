package dev.trunkline.gametest;

import static dev.trunkline.gametest.GameTests.EMPTY_STRUCTURE;

import dev.trunkline.core.service.CustomerBook.Change;
import dev.trunkline.mod.ModContent;
import dev.trunkline.mod.block.CableColour;
import dev.trunkline.mod.block.DeviceSettings;
import dev.trunkline.mod.block.PatchCableBlock;
import dev.trunkline.mod.device.CableDyes;
import dev.trunkline.mod.device.CableGuard;
import dev.trunkline.mod.gui.screen.RouterView;
import dev.trunkline.mod.item.AnalyzerItem;
import java.util.ArrayList;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.BucketItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.piston.PistonBaseBlock;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Cable owners and protected cables. The provider and the stranger
 * are different survival players.
 */
public final class OwnerGameTests {
    private static final BlockPos ACCESS = new BlockPos(1, 2, 1);
    private static final BlockPos STREET = new BlockPos(2, 2, 1);
    private static final BlockPos STREET_END = new BlockPos(3, 2, 1);

    private static Players.Recorder join(GameTestHelper helper, String name) {
        var player = Players.join(helper, name, new BlockPos(3, 2, 5));
        player.setGameMode(GameType.SURVIVAL);
        return player;
    }

    /** Places an item on top of the block below {@code at}, as a player clicking it would. */
    private static InteractionResult put(GameTestHelper helper, Players.Recorder player, Block block, BlockPos at) {
        helper.setBlock(at.below(), Blocks.STONE);
        var stack = new ItemStack(block);
        player.setItemInHand(InteractionHand.MAIN_HAND, stack);
        var clicked = helper.absolutePos(at.below());
        return stack.useOn(new UseOnContext(player, InteractionHand.MAIN_HAND,
                new BlockHitResult(Vec3.atCenterOf(clicked).add(0, 0.5, 0), Direction.UP, clicked, false)));
    }

    private static boolean dig(GameTestHelper helper, Players.Recorder player, BlockPos at) {
        return player.gameMode.destroyBlock(helper.absolutePos(at));
    }

    private static Players.Recorder street(GameTestHelper helper, String name) {
        var provider = join(helper, name + "-isp");
        Devices.place(helper, ACCESS, ModContent.ROUTER, provider);
        Network.service(helper).changeSettings(Network.pos(helper, ACCESS),
                Map.of(DeviceSettings.ROLE, "access", DeviceSettings.KEEP, "true"));
        put(helper, provider, ModContent.COPPER_CABLE, STREET);
        put(helper, provider, ModContent.COPPER_CABLE, STREET_END);
        return provider;
    }

    private static void done(GameTestHelper helper, Players.Recorder... players) {
        for (var player : players) player.leave();
        for (var at : BlockPos.betweenClosed(new BlockPos(0, 1, 0), new BlockPos(7, 5, 7))) {
            helper.setBlock(at, Blocks.AIR);
        }
        helper.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void aStrangerCannotCutTheProvidersCable(GameTestHelper helper) {
        var provider = street(helper, "cut");
        var stranger = join(helper, "cut-stranger");
        dig(helper, stranger, STREET);
        helper.assertBlockPresent(ModContent.COPPER_CABLE, STREET);
        done(helper, provider, stranger);
    }

    private static final BlockPos ASIDE = new BlockPos(2, 2, 2);
    private static final BlockPos FAR = new BlockPos(5, 2, 4);

    private static String owner(GameTestHelper helper, BlockPos at) {
        return Network.engine(helper).cableOwner(Network.pos(helper, at));
    }

    private static boolean kept(GameTestHelper helper, BlockPos at) {
        return !Network.engine(helper).cableProtected(Network.pos(helper, at)).isEmpty();
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void aPlacedCableIsItsPlacersAndProtectedOnlyBesideTheirProtectedDevice(GameTestHelper helper) {
        var provider = street(helper, "owns");
        helper.assertTrue(owner(helper, STREET).equals(provider.getUUID().toString()), "owner");
        helper.assertTrue(kept(helper, STREET) && kept(helper, STREET_END), "protected");
        helper.setBlock(FAR, ModContent.COPPER_CABLE);
        helper.assertTrue(owner(helper, FAR).isEmpty(), "a cable put by a command has no owner");
        Network.service(helper).changeSettings(Network.pos(helper, ACCESS), Map.of(DeviceSettings.KEEP, ""));
        helper.assertTrue(!kept(helper, STREET), "protected without the switch");
        var stranger = join(helper, "owns-stranger");
        helper.assertTrue(dig(helper, stranger, STREET_END), "an unprotected cable is anybody's");
        helper.assertTrue(owner(helper, STREET_END).isEmpty(), "the owner goes with the cable");
        done(helper, provider, stranger);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void theOwnerAndOperatorsAndCreativeModeAreNotHindered(GameTestHelper helper) {
        var provider = street(helper, "free");
        helper.assertTrue(dig(helper, provider, STREET_END), "the owner");
        put(helper, provider, ModContent.COPPER_CABLE, STREET_END);
        var creative = join(helper, "free-creative");
        creative.setGameMode(GameType.CREATIVE);
        helper.assertTrue(dig(helper, creative, STREET_END), "creative mode");
        done(helper, provider, creative);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void miningAProtectedCableMakesNoProgress(GameTestHelper helper) {
        var provider = street(helper, "mine");
        var stranger = join(helper, "mine-stranger");
        var level = helper.getLevel();
        var at = helper.absolutePos(STREET);
        var state = level.getBlockState(at);
        helper.assertTrue(state.getDestroyProgress(stranger, level, at) == 0, "a stranger makes progress");
        helper.assertTrue(state.getDestroyProgress(provider, level, at) > 0, "the owner makes none");
        // A protected device gives no progress either, and says why: no break ever follows which could.
        var device = helper.absolutePos(ACCESS);
        stranger.messages.clear();
        helper.assertTrue(level.getBlockState(device).getDestroyProgress(stranger, level, device) == 0, "the device");
        helper.assertTrue(stranger.messages.stream().anyMatch(m -> m.getContents()
                        instanceof net.minecraft.network.chat.contents.TranslatableContents text
                        && text.getKey().equals("gui.trunkline.device.protected")), "not told why");
        done(helper, provider, stranger);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void nothingOfAStrangersIsNewlyJoined(GameTestHelper helper) {
        var provider = street(helper, "join");
        var stranger = join(helper, "join-stranger");
        put(helper, stranger, ModContent.COPPER_CABLE, ASIDE);
        helper.assertBlockPresent(Blocks.AIR, ASIDE);
        put(helper, stranger, ModContent.PATCH_CABLE, ASIDE);
        helper.assertBlockPresent(Blocks.AIR, ASIDE);
        put(helper, stranger, ModContent.FIBER_CABLE, ASIDE);
        helper.assertBlockPresent(ModContent.FIBER_CABLE, ASIDE);
        helper.setBlock(ASIDE, Blocks.AIR);
        put(helper, stranger, ModContent.NETWORK_SWITCH, ASIDE);
        helper.assertBlockPresent(Blocks.AIR, ASIDE);
        put(helper, stranger, ModContent.CABLE_TAP, ASIDE);
        helper.assertBlockPresent(Blocks.AIR, ASIDE);
        put(helper, provider, ModContent.COPPER_CABLE, ASIDE);
        helper.assertBlockPresent(ModContent.COPPER_CABLE, ASIDE);
        done(helper, provider, stranger);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void aHomeRouterJoinsOnEitherSide(GameTestHelper helper) {
        var provider = street(helper, "home");
        var customer = join(helper, "home-customer");
        for (var at : new BlockPos[] { new BlockPos(2, 2, 2), new BlockPos(3, 2, 0) }) {
            put(helper, customer, ModContent.ROUTER, at);
            helper.assertBlockPresent(ModContent.ROUTER, at);
        }
        helper.assertTrue(kept(helper, STREET), "the street stays protected");
        // The customer's own cable between the router and the street would join: refused.
        put(helper, customer, ModContent.COPPER_CABLE, new BlockPos(3, 2, 2));
        helper.assertBlockPresent(Blocks.AIR, new BlockPos(3, 2, 2));
        done(helper, provider, customer);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void dyeChangesNothingOfAnothersAndJoinsNothingToIt(GameTestHelper helper) {
        var provider = street(helper, "dye");
        var stranger = join(helper, "dye-stranger");
        CableDyes.paint(helper.getLevel(), helper.absolutePos(STREET), CableColour.RED);
        // A cable of another colour first, coloured to match later.
        CableDyes.paint(helper.getLevel(), helper.absolutePos(STREET_END), CableColour.RED);
        put(helper, stranger, ModContent.COPPER_CABLE, new BlockPos(5, 2, 1));
        helper.setBlock(new BlockPos(4, 2, 1), Blocks.AIR);
        put(helper, stranger, ModContent.FIBER_CABLE, ASIDE);
        use(helper, stranger, new ItemStack(Items.BLUE_DYE, 4), STREET);
        helper.assertTrue(colour(helper, STREET) == CableColour.RED, "the protected cable was dyed");
        helper.assertTrue(stranger.getMainHandItem().getCount() == 4, "dye was used up");
        use(helper, stranger, new ItemStack(Items.SHEARS), STREET);
        helper.assertTrue(colour(helper, STREET) == CableColour.RED, "the protected cable was stripped");
        use(helper, provider, new ItemStack(Items.BLUE_DYE), STREET_END);
        helper.assertTrue(colour(helper, STREET_END) == CableColour.BLUE, "the owner could not dye");
        done(helper, provider, stranger);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void aCableOfAnotherColourIsNotDyedIntoTheStreet(GameTestHelper helper) {
        var provider = street(helper, "later");
        var stranger = join(helper, "later-stranger");
        CableDyes.paint(helper.getLevel(), helper.absolutePos(STREET), CableColour.RED);
        CableDyes.paint(helper.getLevel(), helper.absolutePos(STREET_END), CableColour.RED);
        helper.setBlock(ASIDE.below(), Blocks.STONE);
        helper.setBlock(ASIDE, ModContent.COPPER_CABLE.defaultBlockState()
                .setValue(CableColour.PROPERTY, CableColour.GREEN));
        use(helper, stranger, new ItemStack(Items.RED_DYE), ASIDE);
        helper.assertTrue(colour(helper, ASIDE) == CableColour.GREEN, "dyed into the street");
        use(helper, stranger, new ItemStack(Items.SHEARS), ASIDE);
        helper.assertTrue(colour(helper, ASIDE) == CableColour.GREEN, "stripped into the street");
        use(helper, stranger, new ItemStack(Items.BLACK_DYE), ASIDE);
        helper.assertTrue(colour(helper, ASIDE) == CableColour.BLACK, "another colour is free");
        done(helper, provider, stranger);
    }

    private static CableColour colour(GameTestHelper helper, BlockPos at) {
        return CableColour.of(helper.getLevel().getBlockState(helper.absolutePos(at)));
    }

    private static void use(GameTestHelper helper, Players.Recorder player, ItemStack stack, BlockPos at) {
        player.setItemInHand(InteractionHand.MAIN_HAND, stack);
        var clicked = helper.absolutePos(at);
        CableDyes.use(player, helper.getLevel(), InteractionHand.MAIN_HAND,
                new BlockHitResult(Vec3.atCenterOf(clicked), Direction.UP, clicked, false));
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void explosionsPistonsAndWaterLeaveAProtectedCable(GameTestHelper helper) {
        var provider = street(helper, "force");
        var level = helper.getLevel();
        var at = helper.absolutePos(STREET_END);
        var end = helper.absolutePos(FAR);
        helper.setBlock(FAR, ModContent.COPPER_CABLE);
        level.explode(null, at.getX() + 0.5, at.getY() + 0.5, at.getZ() + 1.5, 3, Level.ExplosionInteraction.TNT);
        helper.assertBlockPresent(ModContent.COPPER_CABLE, STREET_END);
        level.explode(null, end.getX() + 0.5, end.getY() + 0.5, end.getZ() + 1.5, 3, Level.ExplosionInteraction.TNT);
        helper.assertBlockPresent(Blocks.AIR, FAR);
        helper.assertTrue(!PistonBaseBlock.isPushable(level.getBlockState(at), level, at, Direction.SOUTH, true,
                Direction.SOUTH), "a piston moves it");
        // Flowing water, and a bucket in a stranger's hand or a dispenser.
        var water = Fluids.FLOWING_WATER.getFlowing(8, false);
        helper.setBlock(STREET_END.above(), Blocks.WATER);
        var bucket = (BucketItem) Items.WATER_BUCKET;
        var stranger = join(helper, "force-stranger");
        helper.assertTrue(!bucket.emptyContents(stranger, level, at, null), "a stranger's bucket");
        helper.assertTrue(!bucket.emptyContents(null, level, at, null), "a dispenser's bucket");
        helper.runAfterDelay(20, () -> {
            helper.assertBlockPresent(ModContent.COPPER_CABLE, STREET_END);
            helper.assertTrue(water.getType() != Fluids.EMPTY, "water");
            done(helper, provider, stranger);
        });
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void theBlockUnderAProtectedPatchCableStays(GameTestHelper helper) {
        var provider = street(helper, "holds");
        put(helper, provider, ModContent.PATCH_CABLE, ASIDE);
        helper.assertBlockPresent(ModContent.PATCH_CABLE, ASIDE);
        var stranger = join(helper, "holds-stranger");
        dig(helper, stranger, ASIDE.below());
        helper.assertBlockPresent(Blocks.STONE, ASIDE.below());
        dig(helper, stranger, ASIDE);
        helper.assertBlockPresent(ModContent.PATCH_CABLE, ASIDE);
        var at = helper.absolutePos(ASIDE.below());
        helper.assertTrue(helper.getLevel().getBlockState(at).getDestroyProgress(stranger, helper.getLevel(), at) == 0,
                "progress on the support");
        helper.getLevel().explode(null, at.getX() + 0.5, at.getY() + 0.5, at.getZ() + 2.5, 4,
                Level.ExplosionInteraction.TNT);
        helper.assertBlockPresent(Blocks.STONE, ASIDE.below());
        helper.assertBlockPresent(ModContent.PATCH_CABLE, ASIDE);
        done(helper, provider, stranger);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void aWrenchPicksUpNoProtectedCableAndTheSpoolJoinsNone(GameTestHelper helper) {
        var provider = street(helper, "tool");
        var stranger = join(helper, "tool-stranger");
        helper.assertTrue(!CableGuard.stopsBreak(stranger, helper.getLevel(), helper.absolutePos(FAR)), "nothing");
        helper.assertTrue(CableGuard.stopsBreak(stranger, helper.getLevel(), helper.absolutePos(STREET)),
                "a wrench asks here");
        // The spool lays fibre, so the street is fibre here. It lays nothing against the protected cable.
        for (var at : new BlockPos[] { STREET, STREET_END }) {
            dig(helper, provider, at);
            put(helper, provider, ModContent.FIBER_CABLE, at);
        }
        helper.setBlock(new BlockPos(2, 2, 4), ModContent.FIBER_CABLE);
        stranger.getInventory().add(new ItemStack(ModContent.FIBER_CABLE, 8));
        var spool = new ItemStack(ModContent.CABLE_SPOOL);
        for (var at : new BlockPos[] { new BlockPos(2, 2, 4), new BlockPos(2, 2, 2) }) {
            helper.setBlock(at.below(), Blocks.STONE);
            stranger.setItemInHand(InteractionHand.OFF_HAND, spool);
            var clicked = helper.absolutePos(at.equals(new BlockPos(2, 2, 4)) ? at : at.below());
            spool.useOn(new UseOnContext(stranger, InteractionHand.OFF_HAND,
                    new BlockHitResult(Vec3.atCenterOf(clicked), Direction.UP, clicked, false)));
        }
        helper.assertBlockPresent(ModContent.FIBER_CABLE, new BlockPos(2, 2, 3));
        helper.assertBlockPresent(Blocks.AIR, new BlockPos(2, 2, 2));
        done(helper, provider, stranger);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void theMastsOfAProtectedTowerAreProtectedLikeIt(GameTestHelper helper) {
        var provider = join(helper, "mast-isp");
        var stranger = join(helper, "mast-stranger");
        var tower = new BlockPos(2, 2, 2);
        var first = tower.above();
        var second = first.above();
        var third = second.above();
        Devices.place(helper, tower, ModContent.RADIO_TOWER, provider);
        Network.service(helper).changeSettings(Network.pos(helper, tower), Map.of(DeviceSettings.KEEP, "true"));
        placeOn(helper, provider, ModContent.TOWER_MAST, first);
        placeOn(helper, provider, ModContent.TOWER_MAST, second);
        helper.assertBlockPresent(ModContent.TOWER_MAST, second);

        dig(helper, stranger, first);
        dig(helper, stranger, second);
        helper.assertBlockPresent(ModContent.TOWER_MAST, first);
        helper.assertBlockPresent(ModContent.TOWER_MAST, second);
        placeOn(helper, stranger, ModContent.TOWER_MAST, third);
        helper.assertBlockPresent(Blocks.AIR, third);
        var level = helper.getLevel();
        var at = helper.absolutePos(second);
        helper.assertTrue(level.getBlockState(at).getDestroyProgress(stranger, level, at) == 0, "progress");
        helper.assertTrue(CableGuard.stopsBreak(stranger, level, at), "a wrench asks here");
        helper.assertTrue(!PistonBaseBlock.isPushable(level.getBlockState(at), level, at, Direction.SOUTH, true,
                Direction.SOUTH), "a piston moves it");
        var bucket = (BucketItem) Items.WATER_BUCKET;
        helper.assertTrue(!bucket.emptyContents(stranger, level, at, null), "a bucket");
        level.explode(null, at.getX() + 0.5, at.getY() + 0.5, at.getZ() + 1.5, 3, Level.ExplosionInteraction.TNT);
        helper.assertBlockPresent(ModContent.TOWER_MAST, first);
        helper.assertBlockPresent(ModContent.TOWER_MAST, second);

        // The owner, creative mode and an unprotected tower.
        helper.assertTrue(dig(helper, provider, second), "the owner");
        placeOn(helper, provider, ModContent.TOWER_MAST, second);
        var creative = join(helper, "mast-creative");
        creative.setGameMode(GameType.CREATIVE);
        helper.assertTrue(dig(helper, creative, second), "creative mode");
        Network.service(helper).changeSettings(Network.pos(helper, tower), Map.of(DeviceSettings.KEEP, ""));
        placeOn(helper, stranger, ModContent.TOWER_MAST, second);
        helper.assertBlockPresent(ModContent.TOWER_MAST, second);
        helper.assertTrue(dig(helper, stranger, second), "an unprotected tower is anybody's");
        done(helper, provider, stranger, creative);
    }

    /** As {@link #put}, against what already stands below. */
    private static void placeOn(GameTestHelper helper, Players.Recorder player, Block block, BlockPos at) {
        var stack = new ItemStack(block);
        player.setItemInHand(InteractionHand.MAIN_HAND, stack);
        var clicked = helper.absolutePos(at.below());
        stack.useOn(new UseOnContext(player, InteractionHand.MAIN_HAND,
                new BlockHitResult(Vec3.atCenterOf(clicked).add(0, 0.5, 0), Direction.UP, clicked, false)));
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void theRestOfAPatchCableStaysWithItsOwner(GameTestHelper helper) {
        var player = join(helper, "piece-owner");
        var at = new BlockPos(2, 2, 2);
        helper.setBlock(at.north(), Blocks.STONE);
        put(helper, player, ModContent.PATCH_CABLE, at);
        var wall = helper.absolutePos(at.north());
        var stack = new ItemStack(ModContent.PATCH_CABLE);
        player.setItemInHand(InteractionHand.MAIN_HAND, stack);
        stack.useOn(new UseOnContext(player, InteractionHand.MAIN_HAND,
                new BlockHitResult(Vec3.atCenterOf(wall).add(0, 0, 0.5), Direction.SOUTH, wall, false)));
        var state = helper.getLevel().getBlockState(helper.absolutePos(at));
        helper.assertTrue(PatchCableBlock.count(state) == 2, "two pieces: " + state);
        helper.assertTrue(dig(helper, player, at), "the owner breaks one");
        helper.assertBlockPresent(ModContent.PATCH_CABLE, at);
        helper.assertTrue(owner(helper, at).equals(player.getUUID().toString()), "the other lost its owner");
        done(helper, player);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void aRouterWhichComesBackAsAnAccessRouterDoesNotJoin(GameTestHelper helper) {
        var provider = street(helper, "back");
        var stranger = join(helper, "back-stranger");
        var own = new BlockPos(6, 2, 5);
        Devices.place(helper, own, ModContent.ROUTER, stranger);
        Network.service(helper).changeSettings(Network.pos(helper, own), Map.of(DeviceSettings.ROLE, "access"));
        dig(helper, stranger, own);
        var carried = helper.getLevel().getEntitiesOfClass(ItemEntity.class,
                new AABB(helper.absolutePos(own)).inflate(2));
        helper.assertTrue(carried.size() == 1, "the router was not dropped: " + carried);
        var stack = carried.getFirst().getItem().copy();
        carried.getFirst().discard();
        stranger.setItemInHand(InteractionHand.MAIN_HAND, stack);
        helper.setBlock(ASIDE.below(), Blocks.STONE);
        var clicked = helper.absolutePos(ASIDE.below());
        stack.useOn(new UseOnContext(stranger, InteractionHand.MAIN_HAND,
                new BlockHitResult(Vec3.atCenterOf(clicked).add(0, 0.5, 0), Direction.UP, clicked, false)));
        helper.assertBlockPresent(Blocks.AIR, ASIDE);
        helper.assertTrue(!stranger.getMainHandItem().isEmpty(), "the router was lost");
        done(helper, provider, stranger);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void aPistonDoesNotPushACableOntoTheStreet(GameTestHelper helper) {
        var provider = street(helper, "push");
        var level = helper.getLevel();
        var from = new BlockPos(2, 2, 3);
        helper.setBlock(from, ModContent.COPPER_CABLE);
        var at = helper.absolutePos(from);
        helper.assertTrue(!PistonBaseBlock.isPushable(level.getBlockState(at), level, at, Direction.NORTH, true,
                Direction.NORTH), "pushed against the protected cable");
        helper.assertTrue(PistonBaseBlock.isPushable(level.getBlockState(at), level, at, Direction.SOUTH, true,
                Direction.SOUTH), "away from it is free");
        done(helper, provider);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void onlyTheOwnersTapReadsAProtectedCable(GameTestHelper helper) {
        var provider = street(helper, "tap");
        var stranger = join(helper, "tap-stranger");
        var engine = Network.engine(helper);
        // Both taps were there before the cable was protected.
        Network.service(helper).changeSettings(Network.pos(helper, ACCESS), Map.of(DeviceSettings.KEEP, ""));
        var theirs = new BlockPos(2, 2, 2);
        var own = new BlockPos(3, 2, 2);
        Devices.place(helper, theirs, ModContent.CABLE_TAP, stranger);
        Devices.place(helper, own, ModContent.CABLE_TAP, provider);
        Network.service(helper).changeSettings(Network.pos(helper, ACCESS), Map.of(DeviceSettings.KEEP, "true"));
        var stolen = new ArrayList<Object>();
        var read = new ArrayList<Object>();
        var first = engine.tap(Network.pos(helper, theirs), stolen::add);
        var second = engine.tap(Network.pos(helper, own), read::add);
        // A computer's card on the street asks for an address: that passes the cable.
        var nic = new BlockPos(3, 2, 0);
        Devices.place(helper, nic, ModContent.NETWORK_INTERFACE, provider);
        // A number of its own, and started: not whatever another test left running.
        engine.attachNic(9377, "eth0", Network.pos(helper, nic));
        engine.host(9377).start();
        helper.runAfterDelay(40, () -> {
            first.close();
            second.close();
            helper.assertTrue(!read.isEmpty(), "the owner's tap reads nothing");
            helper.assertTrue(stolen.isEmpty(), "the stranger read " + stolen);
            done(helper, provider, stranger);
        });
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void oneProviderOnACableAndItsPageSaysSo(GameTestHelper helper) {
        var provider = street(helper, "one");
        var stranger = join(helper, "one-stranger");
        var later = new BlockPos(3, 2, 2);
        // Nothing keeps the stranger off an unprotected cable, but it stays the provider's.
        Network.service(helper).changeSettings(Network.pos(helper, ACCESS), Map.of(DeviceSettings.KEEP, ""));
        helper.runAfterDelay(2, () -> {
            Devices.place(helper, later, ModContent.ROUTER, stranger);
            Network.service(helper).changeSettings(Network.pos(helper, later), Map.of(DeviceSettings.ROLE, "access"));
            helper.runAfterDelay(3, () -> {
                var engine = Network.engine(helper);
                var taken = engine.providerTaken(Network.pos(helper, later));
                helper.assertTrue(taken != null && taken.owner().equals(provider.getUUID().toString()),
                        "the later one serves: " + taken);
                helper.assertTrue(engine.providerTaken(Network.pos(helper, ACCESS)) == null, "the first is shut");
                var view = (RouterView) Network.service(helper).screens().open(stranger,
                        helper.absolutePos(later));
                helper.assertTrue(view.health().problems().getFirst().text().key()
                        .equals("gui.trunkline.problem.provider_taken"), "page: " + view.health());
                helper.assertTrue(AnalyzerItem.report(Network.service(helper), stranger, Component.literal("r"),
                        Network.pos(helper, later)).toString().contains("detail.provider_taken"), "analyzer");
                helper.setBlock(ACCESS, Blocks.AIR);
                helper.runAfterDelay(3, () -> {
                    helper.assertTrue(engine.providerTaken(Network.pos(helper, later)) == null, "nobody took over");
                    done(helper, provider, stranger);
                });
            });
        });
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void aBlockFollowsTheCustomerAndNotToSomebodyElse(GameTestHelper helper) {
        var provider = street(helper, "block");
        var customer = join(helper, "block-customer");
        var other = join(helper, "block-other");
        var first = new BlockPos(2, 2, 2);
        var second = new BlockPos(3, 2, 2);
        var third = new BlockPos(3, 2, 0);
        Devices.place(helper, first, ModContent.ROUTER, customer);
        helper.runAfterDelay(3, () -> {
            var engine = Network.engine(helper);
            var access = engine.router(Network.pos(helper, ACCESS));
            var blocked = engine.deviceId(Network.pos(helper, first));
            access.change(blocked, new Change().blocked(true));
            helper.setBlock(first, Blocks.AIR);
            Devices.place(helper, second, ModContent.ROUTER, customer);
            Devices.place(helper, third, ModContent.ROUTER, other);
            helper.runAfterDelay(3, () -> {
                var replaced = engine.deviceId(Network.pos(helper, second));
                var stranger = engine.deviceId(Network.pos(helper, third));
                helper.assertTrue(access.barred().contains(replaced), "a new router gets around the block");
                helper.assertTrue(!access.barred().contains(stranger), "somebody else is blocked");
                var view = (RouterView) Network.service(helper).screens().open(provider,
                        helper.absolutePos(ACCESS));
                helper.assertTrue(view.customers().stream().filter(c -> c.online() && c.blocked()).count() == 1,
                        "customers: " + view.customers());
                access.change(replaced, new Change().blocked(false));
                helper.assertTrue(access.barred().isEmpty(), "still blocked: " + access.barred());
                done(helper, provider, customer, other);
            });
        });
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void twoRoutersOnACableAreWarnedAboutUntilOneGoes(GameTestHelper helper) {
        var first = join(helper, "two-first");
        var second = join(helper, "two-second");
        var left = new BlockPos(1, 2, 1);
        var middle = new BlockPos(2, 2, 1);
        var right = new BlockPos(3, 2, 1);
        Devices.place(helper, left, ModContent.ROUTER, first);
        helper.setBlock(middle, ModContent.COPPER_CABLE);
        Devices.place(helper, right, ModContent.ROUTER, second);
        helper.runAfterDelay(3, () -> {
            var service = Network.service(helper);
            var view = (RouterView) service.screens().open(first, helper.absolutePos(left));
            helper.assertTrue(view.health().problems().getFirst().text().key()
                    .equals("gui.trunkline.problem.two_dhcp"), "another owner's is not named: " + view.health());
            service.screens().close(first);
            // With one owner it is named, with its place.
            helper.setBlock(right, Blocks.AIR);
            Devices.place(helper, right, ModContent.ROUTER, first);
            helper.runAfterDelay(3, () -> {
                var named = (RouterView) service.screens().open(first, helper.absolutePos(left));
                var text = named.health().problems().getFirst().text();
                var at = helper.absolutePos(right);
                helper.assertTrue(text.key().equals("gui.trunkline.problem.two_dhcp_own")
                        && text.args().contains(at.getX() + " " + at.getY() + " " + at.getZ()), "page: " + text);
                helper.assertTrue(AnalyzerItem.report(service, first, Component.literal("r"),
                        Network.pos(helper, left)).toString().contains("detail.two_dhcp_own"), "analyzer");
                service.screens().close(first);
                helper.setBlock(right, Blocks.AIR);
                helper.runAfterDelay(3, () -> {
                    helper.assertTrue(service.engine().secondAddressGiver(Network.pos(helper, left)) == null,
                            "the warning stays");
                    done(helper, first, second);
                });
            });
        });
    }
}
