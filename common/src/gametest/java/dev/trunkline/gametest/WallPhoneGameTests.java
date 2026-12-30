package dev.trunkline.gametest;

import dev.trunkline.mod.gui.phone.PhoneAction;
import static dev.trunkline.gametest.GameTests.EMPTY_STRUCTURE;

import dev.trunkline.core.graph.NodeKind;
import dev.trunkline.mod.ModContent;
import dev.trunkline.mod.block.CableShapes;
import dev.trunkline.mod.block.DeviceStates;
import dev.trunkline.mod.block.NetworkBlock;
import dev.trunkline.mod.block.PhoneBlock;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

/** The telephone on a desk and on a wall. */
public final class WallPhoneGameTests {
    private static final BlockPos WALL = new BlockPos(3, 2, 3);

    private static void place(GameTestHelper helper, Players.Recorder player, BlockPos against, Direction face) {
        var stack = new ItemStack(ModContent.PHONE);
        player.setItemInHand(InteractionHand.MAIN_HAND, stack);
        var at = helper.absolutePos(against);
        stack.useOn(new UseOnContext(player, InteractionHand.MAIN_HAND,
                new BlockHitResult(Vec3.atCenterOf(at), face, at, false)));
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void itHangsOnASideAndStandsOnATop(GameTestHelper helper) {
        var player = Players.join(helper, "caller", new BlockPos(1, 2, 1));
        helper.setBlock(WALL, Blocks.STONE);
        for (var face : Direction.Plane.HORIZONTAL) {
            var at = WALL.relative(face);
            place(helper, player, WALL, face);
            var state = helper.getBlockState(at);
            helper.assertTrue(state.getValue(PhoneBlock.WALL) && state.getValue(PhoneBlock.FACING) == face,
                    "hung facing away from the wall, " + face);
            helper.assertTrue(Network.node(helper, at).kind() == NodeKind.PHONE, "a telephone of the network");
            Network.clear(helper, at);
        }
        place(helper, player, WALL, Direction.UP);
        helper.assertTrue(!helper.getBlockState(WALL.above()).getValue(PhoneBlock.WALL), "stands on a top");
        Network.clear(helper, WALL, WALL.above());
        helper.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void onAWallItShowsItsCallAndCablesReachIt(GameTestHelper helper) {
        var at = WALL.north();
        for (var facing : Direction.Plane.HORIZONTAL) {
            for (var call : DeviceStates.Call.values()) {
                var state = ModContent.PHONE.defaultBlockState().setValue(PhoneBlock.WALL, true)
                        .setValue(PhoneBlock.FACING, facing).setValue(DeviceStates.CALL, call);
                helper.setBlock(at, state);
                var level = helper.getLevel();
                var shape = level.getBlockState(helper.absolutePos(at))
                        .getShape(level, helper.absolutePos(at));
                helper.assertTrue(!shape.isEmpty(), "a shape for " + call + " " + facing);
                int signal = level.getBlockState(helper.absolutePos(at))
                        .getAnalogOutputSignal(level, helper.absolutePos(at));
                helper.assertTrue(signal == (call == DeviceStates.Call.RINGING ? 15
                        : call == DeviceStates.Call.ACTIVE ? 10 : 0), "comparator while " + call);
                for (var side : Direction.values()) {
                    var cable = at.relative(side);
                    helper.setBlock(cable, ModContent.COPPER_CABLE);
                    var body = ((NetworkBlock) state.getBlock()).body(state)
                            .move(-side.getStepX() * 16, -side.getStepY() * 16, -side.getStepZ() * 16).inflate(0.01);
                    var absolute = helper.absolutePos(cable);
                    helper.assertTrue(CableShapes.plugs(level, absolute, level.getBlockState(absolute)).stream()
                            .anyMatch(p -> p.box().intersects(body)), "no plug reaches it from " + side);
                    Network.clear(helper, cable);
                }
                Network.clear(helper, at);
            }
        }
        helper.succeed();
    }

    /** An unplugged phone keeps its address for a while, and says all the same that it has no network. */
    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 400)
    public void unpluggedItSaysSo(GameTestHelper helper) {
        var player = Players.join(helper, "unplugged", new BlockPos(1, 2, 3));
        var router = new BlockPos(1, 2, 2);
        var cable = new BlockPos(2, 2, 2);
        var phone = new BlockPos(3, 2, 2);
        Devices.place(helper, router, ModContent.ROUTER, player);
        helper.setBlock(cable, ModContent.COPPER_CABLE);
        Devices.place(helper, phone, ModContent.PHONE, player);
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(Devices.open(helper, player, phone).online(), "no network"))
                .thenExecute(() -> {
                    Network.clear(helper, cable);
                    helper.assertTrue(!Devices.open(helper, player, phone).online(), "still online without a cable");
                })
                .thenSucceed();
    }

    /** A call which got nowhere, here to an address nobody has, is kept in the recent calls with why. */
    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 800)
    public void aFailedCallIsRememberedWithItsReason(GameTestHelper helper) {
        var player = Players.join(helper, "recents", new BlockPos(1, 2, 3));
        var router = new BlockPos(1, 2, 2);
        var cable = new BlockPos(2, 2, 2);
        var phone = new BlockPos(3, 2, 2);
        Devices.place(helper, router, ModContent.ROUTER, player);
        helper.setBlock(cable, ModContent.COPPER_CABLE);
        Devices.place(helper, phone, ModContent.PHONE, player);
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(Devices.open(helper, player, phone).online(), "no network"))
                .thenExecute(() -> Devices.act(helper, player, phone, new PhoneAction.Dial("ip:10.99.0.1")))
                .thenWaitUntil(() -> {
                    var recents = Devices.open(helper, player, phone).recents();
                    helper.assertTrue(!recents.isEmpty() && !recents.getFirst().reason().isEmpty(),
                            "recents: " + recents);
                })
                .thenExecute(() -> {
                    player.leave();
                    Network.clear(helper, router, cable, phone);
                })
                .thenSucceed();
    }
}
