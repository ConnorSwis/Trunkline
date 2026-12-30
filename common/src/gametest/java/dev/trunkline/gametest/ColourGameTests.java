package dev.trunkline.gametest;

import static dev.trunkline.gametest.GameTests.EMPTY_STRUCTURE;

import dev.trunkline.core.engine.NetEngine;
import dev.trunkline.core.graph.NodeSpec;
import dev.trunkline.core.graph.PortRef;
import dev.trunkline.mod.ModContent;
import dev.trunkline.mod.block.CableColour;
import dev.trunkline.mod.device.CableDyes;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.PipeBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

/** Coloured cables: what connects, dyeing in place, placing, and that the colour is kept. */
public final class ColourGameTests {
    private static final BlockPos LEFT = new BlockPos(1, 2, 1);
    private static final BlockPos ONE = new BlockPos(2, 2, 1);
    private static final BlockPos TWO = new BlockPos(3, 2, 1);
    private static final BlockPos RIGHT = new BlockPos(4, 2, 1);

    private static BlockState copper(CableColour colour) {
        return ModContent.COPPER_CABLE.defaultBlockState().setValue(CableColour.PROPERTY, colour);
    }

    private static boolean linked(GameTestHelper helper, NetEngine engine, BlockPos a, BlockPos b) {
        var topology = engine.topology();
        var one = topology.segmentOf(PortRef.device(Network.pos(helper, a)));
        return one != null && one == topology.segmentOf(PortRef.device(Network.pos(helper, b)));
    }

    private static void line(GameTestHelper helper, CableColour one, CableColour two) {
        helper.setBlock(LEFT, ModContent.NETWORK_SWITCH);
        helper.setBlock(RIGHT, ModContent.NETWORK_SWITCH);
        helper.setBlock(ONE, copper(one));
        helper.setBlock(TWO, copper(two));
    }

    private static boolean drawn(GameTestHelper helper) {
        return helper.getBlockState(ONE).getValue(PipeBlock.EAST)
                && helper.getBlockState(TWO).getValue(PipeBlock.WEST);
    }

    private static void expect(GameTestHelper helper, boolean joined, String what) {
        helper.assertTrue(linked(helper, Network.engine(helper), LEFT, RIGHT) == joined, "network: " + what);
        helper.assertTrue(drawn(helper) == joined, "picture: " + what);
    }

    /** A change of a device's state (a light) sends no data with it; a change of its colour does. */
    @GameTest(template = EMPTY_STRUCTURE)
    public void aDeviceSendsItsDataOnlyWhenItHasChanged(GameTestHelper helper) {
        var at = new BlockPos(2, 2, 2);
        helper.setBlock(at, dev.trunkline.mod.ModContent.NETWORK_SWITCH);
        var entity = (dev.trunkline.mod.block.DeviceBlockEntity) helper.getLevel()
                .getBlockEntity(helper.absolutePos(at));
        helper.assertTrue(entity.getUpdatePacket() != null, "a new block says nothing");
        helper.startSequence()
                .thenExecuteAfter(5, () -> {
                    helper.assertTrue(entity.getUpdatePacket() == null, "data sent with nothing changed");
                    entity.setAccent(0x123456);
                    helper.assertTrue(entity.getUpdatePacket() != null, "a colour is not sent");
                    var tag = entity.getUpdateTag(helper.getLevel().registryAccess());
                    helper.assertTrue(tag.getInt("accent") == 0x123456, "wrong colour: " + tag);
                })
                .thenExecuteAfter(5, () -> {
                    helper.assertTrue(entity.getUpdatePacket() == null, "data sent again");
                    var tag = entity.getUpdateTag(helper.getLevel().registryAccess());
                    helper.assertTrue(tag.getInt("accent") == 0x123456, "a later loader has no colour: " + tag);
                    entity.setAccent(dev.trunkline.mod.block.Accent.NONE);
                    helper.assertTrue(entity.getUpdatePacket() != null, "taking a colour away is not sent");
                    tag = entity.getUpdateTag(helper.getLevel().registryAccess());
                    helper.assertTrue(tag.getInt("accent") < 0, "colour still there: " + tag);
                })
                .thenSucceed();
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void differentColoursStayApartAndUncolouredJoins(GameTestHelper helper) {
        line(helper, CableColour.RED, CableColour.BLUE);
        expect(helper, false, "red and blue");
        line(helper, CableColour.RED, CableColour.NONE);
        expect(helper, true, "red and uncoloured");
        line(helper, CableColour.RED, CableColour.RED);
        expect(helper, true, "red and red");
        Network.clear(helper, LEFT, ONE, TWO, RIGHT);
        helper.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void dyeingInPlaceSplitsAndJoinsTheNetwork(GameTestHelper helper) {
        var level = helper.getLevel();
        line(helper, CableColour.NONE, CableColour.NONE);
        expect(helper, true, "plain");
        CableDyes.paint(level, helper.absolutePos(ONE), CableColour.LIME);
        CableDyes.paint(level, helper.absolutePos(TWO), CableColour.PINK);
        expect(helper, false, "lime and pink");
        helper.assertTrue(Network.node(helper, ONE).attribute(NodeSpec.COLOUR).equals("lime"), "node colour");
        CableDyes.paint(level, helper.absolutePos(TWO), CableColour.NONE);
        expect(helper, true, "lime and plain again");
        helper.assertTrue(Network.node(helper, TWO).attribute(NodeSpec.COLOUR).isEmpty(), "node colour removed");
        Network.clear(helper, LEFT, ONE, TWO, RIGHT);
        helper.succeed();
    }

    private static void use(GameTestHelper helper, Players.Recorder player, BlockPos relative) {
        var at = helper.absolutePos(relative);
        CableDyes.use(player, helper.getLevel(), InteractionHand.MAIN_HAND,
                new BlockHitResult(Vec3.atCenterOf(at), Direction.UP, at, false));
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void sneakingDyesTheRunAtOneDyeForEightAndShearsTakeItOff(GameTestHelper helper) {
        var run = new java.util.ArrayList<BlockPos>();
        for (int x = 0; x < 7; x++) run.add(new BlockPos(x, 2, 2));
        for (int z = 3; z < 6; z++) run.add(new BlockPos(6, 2, z));
        run.forEach(at -> helper.setBlock(at, copper(CableColour.NONE)));
        var player = Players.join(helper, "painter", new BlockPos(1, 2, 4));
        player.setGameMode(GameType.SURVIVAL);
        player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.RED_DYE, 3));
        player.setShiftKeyDown(true);
        use(helper, player, run.getFirst());
        for (var at : run) {
            helper.assertTrue(CableColour.of(helper.getBlockState(at)) == CableColour.RED, "not red at " + at);
        }
        helper.assertTrue(player.getMainHandItem().getCount() == 1, "ten blocks cost two dyes");
        player.setShiftKeyDown(false);
        player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.SHEARS));
        use(helper, player, run.getFirst());
        helper.assertTrue(CableColour.of(helper.getBlockState(run.getFirst())) == CableColour.NONE, "shears");
        helper.assertTrue(CableColour.of(helper.getBlockState(run.get(1))) == CableColour.RED, "shears take one");
        run.forEach(at -> Network.clear(helper, at));
        helper.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void aCablePutAgainstAColouredOneTakesItsColour(GameTestHelper helper) {
        helper.setBlock(ONE, copper(CableColour.CYAN));
        var player = Players.join(helper, "layer", new BlockPos(1, 2, 4));
        var stack = new ItemStack(ModContent.FIBER_CABLE);
        player.setItemInHand(InteractionHand.MAIN_HAND, stack);
        var at = helper.absolutePos(ONE);
        stack.useOn(new UseOnContext(player, InteractionHand.MAIN_HAND,
                new BlockHitResult(Vec3.atCenterOf(at), Direction.EAST, at, false)));
        helper.assertTrue(CableColour.of(helper.getBlockState(TWO)) == CableColour.CYAN, "colour taken over");
        helper.assertTrue(BuiltInRegistries.BLOCK.getKey(helper.getBlockState(TWO).getBlock()).getPath()
                .equals("fiber_cable"), "fibre placed");
        Network.clear(helper, ONE, TWO);
        helper.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void theColourSurvivesSavingAndAStaleNetworkIsPutRight(GameTestHelper helper) {
        var service = Network.service(helper);
        var level = helper.getLevel();
        line(helper, CableColour.RED, CableColour.BLUE);
        var state = helper.getBlockState(ONE);
        var read = NbtUtils.readBlockState(BuiltInRegistries.BLOCK.asLookup(), NbtUtils.writeBlockState(state));
        helper.assertTrue(read.equals(state), "the block state is saved whole");
        var loaded = NetEngine.load(service.config().limits, 1, (host, name, args) -> {
        }, service.engine().save());
        helper.assertTrue(!linked(helper, loaded, LEFT, RIGHT), "still apart after a restart");
        helper.assertTrue(loaded.node(Network.pos(helper, ONE)).attribute(NodeSpec.COLOUR).equals("red"), "kept");
        // The network saved before the dyeing: the block wins.
        var stale = Network.node(helper, ONE);
        service.engine().put(NodeSpec.cable(stale.pos(), stale.medium()));
        var at = helper.absolutePos(ONE);
        service.reconcile(level, new ChunkPos(at));
        helper.assertTrue(Network.node(helper, ONE).attribute(NodeSpec.COLOUR).equals("red"), "put right");
        Network.clear(helper, LEFT, ONE, TWO, RIGHT);
        helper.succeed();
    }
}
