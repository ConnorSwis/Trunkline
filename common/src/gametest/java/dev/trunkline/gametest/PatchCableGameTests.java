package dev.trunkline.gametest;

import static dev.trunkline.gametest.GameTests.EMPTY_STRUCTURE;

import dev.trunkline.core.graph.PortRef;
import dev.trunkline.core.graph.Wires;
import dev.trunkline.mod.ModContent;
import dev.trunkline.mod.block.CableColour;
import dev.trunkline.mod.block.CableShapes;
import dev.trunkline.mod.block.PatchCableBlock;
import dev.trunkline.mod.block.PatchShapes;
import dev.trunkline.mod.device.CableDyes;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.commands.arguments.EntityAnchorArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

/** Patch cable laid on surfaces: placing, breaking, support, and every link rule in the running network. */
public final class PatchCableGameTests {
    private static final BlockPos C = new BlockPos(3, 3, 3);
    private static final Direction[] SIDES = Direction.values();

    private static BlockState patch(Direction... sides) {
        return ((PatchCableBlock) ModContent.PATCH_CABLE).on(sides);
    }

    private static boolean across(Direction a, Direction b) {
        return a.getAxis() != b.getAxis();
    }

    private static boolean joined(GameTestHelper helper, BlockPos a, BlockPos b) {
        var engine = Network.engine(helper);
        engine.settle();
        var topology = engine.topology();
        var one = topology.segmentOf(PortRef.device(Network.pos(helper, a)));
        return one != null && one == topology.segmentOf(PortRef.device(Network.pos(helper, b)));
    }

    private static void block(GameTestHelper helper, BlockPos pos) {
        helper.setBlock(pos, Blocks.STONE);
    }

    private static void aSwitch(GameTestHelper helper, BlockPos pos) {
        helper.setBlock(pos, ModContent.NETWORK_SWITCH);
    }

    /** Empties the test's space, cables first so that nothing drops. */
    private static void wipe(GameTestHelper helper) {
        for (int pass = 0; pass < 2; pass++) {
            for (var pos : BlockPos.betweenClosed(0, 0, 0, 7, 7, 7)) {
                var state = helper.getBlockState(pos);
                if (!state.isAir() && (pass == 1 || state.is(ModContent.PATCH_CABLE))) {
                    helper.setBlock(pos, Blocks.AIR);
                }
            }
        }
    }

    // ---- links ----

    @GameTest(template = EMPTY_STRUCTURE)
    public void alongAFloorWallOrCeilingToTheSameSideOnly(GameTestHelper helper) {
        for (var side : SIDES) {
            for (var toward : SIDES) {
                if (!across(side, toward)) continue;
                var first = C;
                var second = C.relative(toward);
                var a = C.relative(toward.getOpposite());
                var b = second.relative(toward);
                block(helper, first.relative(side));
                block(helper, second.relative(side));
                aSwitch(helper, a);
                aSwitch(helper, b);
                helper.setBlock(first, patch(side));
                helper.setBlock(second, patch(side));
                var what = side + " towards " + toward;
                helper.assertTrue(joined(helper, a, b), "no link " + what);
                // A piece on another side of the next space is not the same wire.
                for (var other : SIDES) {
                    if (other == side || other == toward || other == toward.getOpposite()) continue;
                    var support = second.relative(other);
                    block(helper, support);
                    helper.setBlock(second, patch(other));
                    // It reaches b, which stands beside it, but the piece behind does not reach it.
                    helper.assertTrue(!joined(helper, a, b), "linked " + side + " to " + other + " towards " + toward);
                    helper.setBlock(second, patch(side));
                    helper.setBlock(support, Blocks.AIR);
                    if (other == side.getOpposite()) continue;
                }
                wipe(helper);
            }
        }
        helper.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void insideOneSpaceAdjoiningSidesJoinAndOppositeOnesStaySeparate(GameTestHelper helper) {
        var east = C.east(2);
        var west = C.west(2);
        var north = C.north(2);
        var south = C.south(2);
        // A wire on the floor east and west, one on the ceiling north and south, crossing in one space.
        for (var pos : List.of(C, C.east(), C.west(), C.north(), C.south())) {
            block(helper, pos.below());
            block(helper, pos.above());
        }
        helper.setBlock(C, patch(Direction.DOWN, Direction.UP));
        helper.setBlock(C.east(), patch(Direction.DOWN));
        helper.setBlock(C.west(), patch(Direction.DOWN));
        helper.setBlock(C.north(), patch(Direction.UP));
        helper.setBlock(C.south(), patch(Direction.UP));
        for (var pos : List.of(east, west, north, south)) aSwitch(helper, pos);
        helper.assertTrue(joined(helper, east, west), "the floor wire is cut");
        helper.assertTrue(joined(helper, north, south), "the ceiling wire is cut");
        helper.assertTrue(!joined(helper, east, north), "floor and ceiling wires are one");
        // A piece on a wall of the crossing joins them.
        block(helper, C.relative(Direction.EAST).above(0).below(0));
        helper.setBlock(C.east(), patch(Direction.DOWN));
        helper.setBlock(C, patch(Direction.DOWN, Direction.UP, Direction.EAST));
        helper.assertTrue(joined(helper, east, north), "a wall piece does not join floor and ceiling");
        wipe(helper);
        // Every adjoining pair: floor to wall, wall to wall, wall to ceiling.
        for (var one : SIDES) {
            for (var two : SIDES) {
                if (!across(one, two)) continue;
                var level = helper.getLevel();
                block(helper, C.relative(one));
                block(helper, C.relative(two));
                helper.setBlock(C, patch(one, two));
                var links = PatchShapes.links(level, helper.absolutePos(C), level.getBlockState(helper.absolutePos(C)));
                helper.assertTrue(links.stream().filter(l -> l.how() == Wires.How.INSIDE).count() == 2,
                        one + " and " + two + " are not joined: " + links);
                wipe(helper);
            }
        }
        helper.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void roundAnOuterEdgeUnlessTheCornerIsFull(GameTestHelper helper) {
        for (var side : SIDES) {
            for (var toward : SIDES) {
                if (!across(side, toward)) continue;
                var support = C.relative(side);
                var far = support.relative(toward);
                var corner = C.relative(toward);
                var a = C.relative(toward.getOpposite());
                var b = far.relative(side);
                var what = side + " round to " + toward;
                block(helper, support);
                helper.setBlock(C, patch(side));
                helper.setBlock(far, patch(toward.getOpposite()));
                aSwitch(helper, a);
                aSwitch(helper, b);
                helper.assertTrue(joined(helper, a, b), "no link " + what);
                var level = helper.getLevel();
                for (var pos : List.of(C, far)) {
                    var pieces = PatchShapes.pieces(level, helper.absolutePos(pos),
                            level.getBlockState(helper.absolutePos(pos)));
                    var edge = pos == C ? toward : side.getOpposite();
                    helper.assertTrue(pieces.stream().anyMatch(p -> reaches(p.box(), edge)),
                            "no arm to the edge " + what);
                }
                block(helper, corner);
                helper.assertTrue(!joined(helper, a, b), "linked through a full corner " + what);
                helper.setBlock(corner, Blocks.GLASS);
                helper.assertTrue(!joined(helper, a, b), "linked through glass at the corner " + what);
                helper.setBlock(corner, Blocks.OAK_SLAB);
                helper.assertTrue(joined(helper, a, b), "a slab at the corner cuts it " + what);
                helper.setBlock(corner, Blocks.AIR);
                helper.assertTrue(joined(helper, a, b), "not linked again " + what);
                wipe(helper);
            }
        }
        helper.succeed();
    }

    private static boolean reaches(AABB box, Direction side) {
        return side.getAxisDirection() == Direction.AxisDirection.POSITIVE ? box.max(side.getAxis()) >= 16
                : box.min(side.getAxis()) <= 0;
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void intoMachinesAndCopperBesideIt(GameTestHelper helper) {
        for (var side : SIDES) {
            for (var toward : SIDES) {
                if (!across(side, toward)) continue;
                var what = side + " towards " + toward;
                var a = C.relative(toward.getOpposite());
                var b = C.relative(toward);
                block(helper, C.relative(side));
                aSwitch(helper, a);
                aSwitch(helper, b);
                helper.setBlock(C, patch(side));
                helper.assertTrue(joined(helper, a, b), "no link into the machine " + what);
                // Thick copper in the machine's place, with the machine behind it; fibre does not join.
                var behind = b.relative(toward);
                aSwitch(helper, behind);
                helper.setBlock(b, ModContent.COPPER_CABLE);
                helper.assertTrue(joined(helper, a, behind), "no link into copper " + what);
                helper.setBlock(b, ModContent.FIBER_CABLE);
                helper.assertTrue(!joined(helper, a, behind), "linked to fibre " + what);
                wipe(helper);
            }
        }
        helper.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void intoTheMachineItLiesOnAndNeverACable(GameTestHelper helper) {
        for (var side : SIDES) {
            var under = C.relative(side);
            var toward = side.getAxis() == Direction.Axis.Y ? Direction.EAST : Direction.UP;
            var a = C.relative(toward);
            for (var machine : List.of(ModContent.ROUTER, ModContent.NETWORK_INTERFACE, ModContent.NETWORK_SWITCH)) {
                helper.setBlock(under, machine);
                aSwitch(helper, a);
                helper.setBlock(C, patch(side));
                var level = helper.getLevel();
                var at = helper.absolutePos(C);
                var links = PatchShapes.links(level, at, level.getBlockState(at));
                helper.assertTrue(links.stream().anyMatch(l -> l.how() == Wires.How.ONTO),
                        "not plugged into " + machine + " " + side);
                helper.assertTrue(PatchShapes.pieces(level, at, level.getBlockState(at)).stream()
                        .anyMatch(p -> p.skin() == CableShapes.Skin.PLUG && reaches(p.box(), side)),
                        "no plug drawn " + side);
                var engine = Network.engine(helper);
                engine.settle();
                var port = machine == ModContent.ROUTER
                        ? new PortRef(Network.pos(helper, under), side.getOpposite().ordinal())
                        : PortRef.device(Network.pos(helper, under));
                var mine = engine.topology().segmentOf(PortRef.device(Network.pos(helper, a)));
                helper.assertTrue(mine != null && mine == engine.topology().segmentOf(port),
                        "no link into " + machine + " under " + side);
                wipe(helper);
            }
            // A thick cable under a piece holds nothing, and were it to, would not be linked.
            helper.setBlock(under, ModContent.COPPER_CABLE);
            aSwitch(helper, under.relative(side));
            aSwitch(helper, a);
            helper.setBlock(C, patch(side));
            helper.assertTrue(!joined(helper, a, under.relative(side)), "linked to the cable it lies on " + side);
            wipe(helper);
        }
        helper.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void upAWallOverTheEdgeIntoAMachineOnIt(GameTestHelper helper) {
        for (var side : Direction.Plane.HORIZONTAL) {
            var support = C.relative(side);
            var machine = support.above();
            var a = C.relative(side.getClockWise());
            block(helper, support);
            aSwitch(helper, machine);
            aSwitch(helper, a);
            helper.setBlock(C, patch(side));
            helper.assertTrue(joined(helper, a, machine), "no link over the edge " + side);
            var level = helper.getLevel();
            var pieces = PatchShapes.pieces(level, helper.absolutePos(C), level.getBlockState(helper.absolutePos(C)));
            helper.assertTrue(pieces.stream().anyMatch(p -> p.box().maxY > 16 && p.skin() == CableShapes.Skin.PLUG),
                    "nothing drawn up to the machine " + side);
            block(helper, C.above());
            helper.assertTrue(!joined(helper, a, machine), "linked through a full block above " + side);
            helper.setBlock(C.above(), Blocks.AIR);
            helper.assertTrue(joined(helper, a, machine), "not linked again " + side);
            wipe(helper);
        }
        helper.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void differentColoursStayApartAndDyeFollowsTheWire(GameTestHelper helper) {
        var red = patch(Direction.DOWN).setValue(CableColour.PROPERTY, CableColour.RED);
        var blue = patch(Direction.DOWN).setValue(CableColour.PROPERTY, CableColour.BLUE);
        var a = C.west();
        var b = C.east(2);
        block(helper, C.below());
        block(helper, C.east().below());
        aSwitch(helper, a);
        aSwitch(helper, b);
        helper.setBlock(C, red);
        helper.setBlock(C.east(), blue);
        helper.assertTrue(!joined(helper, a, b), "red joins blue");
        helper.setBlock(C.east(), red);
        helper.assertTrue(joined(helper, a, b), "red does not join red");
        // Dyeing the run follows it round an edge, and not to the piece which only lies beside it.
        wipe(helper);
        var support = C.below();
        block(helper, support);
        helper.setBlock(C, patch(Direction.DOWN));
        var round = support.east();
        helper.setBlock(round, patch(Direction.WEST));
        var apart = C.east();
        block(helper, apart.above());
        helper.setBlock(apart, patch(Direction.UP));
        var player = helper.makeMockServerPlayerInLevel();
        try {
            player.setShiftKeyDown(true);
            player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(net.minecraft.world.item.Items.RED_DYE, 16));
            var at = helper.absolutePos(C);
            CableDyes.use(player, helper.getLevel(), InteractionHand.MAIN_HAND,
                    new BlockHitResult(Vec3.atBottomCenterOf(at), Direction.UP, at, false));
            helper.assertTrue(CableColour.of(helper.getBlockState(C)) == CableColour.RED
                    && CableColour.of(helper.getBlockState(round)) == CableColour.RED, "the run is not dyed");
            helper.assertTrue(CableColour.of(helper.getBlockState(apart)) == CableColour.NONE, "a loose piece is dyed");
        } finally {
            leave(helper, player);
        }
        wipe(helper);
        helper.succeed();
    }

    // ---- placing ----

    private static ServerPlayer player(GameTestHelper helper, int count) {
        var player = helper.makeMockServerPlayerInLevel();
        player.setGameMode(GameType.SURVIVAL);
        player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModContent.PATCH_CABLE, count));
        var at = helper.absoluteVec(new Vec3(1.5, 1, 1.5));
        player.moveTo(at.x, at.y, at.z);
        return player;
    }

    private static void leave(GameTestHelper helper, ServerPlayer player) {
        helper.getLevel().getServer().getPlayerList().remove(player);
    }

    /** A click with the held item on the block at {@code pos}, on {@code face}, at a point within it. */
    private static void click(GameTestHelper helper, ServerPlayer player, BlockPos pos, Direction face, double x,
            double y, double z) {
        var at = helper.absolutePos(pos);
        var hit = new BlockHitResult(new Vec3(at.getX() + x, at.getY() + y, at.getZ() + z), face, at, false);
        player.getItemInHand(InteractionHand.MAIN_HAND)
                .useOn(new UseOnContext(player, InteractionHand.MAIN_HAND, hit));
    }

    /** A click on the middle of a face. */
    private static void click(GameTestHelper helper, ServerPlayer player, BlockPos pos, Direction face) {
        click(helper, player, pos, face, 0.5 + face.getStepX() * 0.5, 0.5 + face.getStepY() * 0.5,
                0.5 + face.getStepZ() * 0.5);
    }

    private static boolean is(GameTestHelper helper, BlockPos pos, Direction... sides) {
        var state = helper.getBlockState(pos);
        return state.is(ModContent.PATCH_CABLE) && state.getValue(PatchCableBlock.SIDES)
                .equals(patch(sides).getValue(PatchCableBlock.SIDES));
    }

    private static int held(ServerPlayer player) {
        return player.getItemInHand(InteractionHand.MAIN_HAND).getCount();
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void aPieceGoesOnTheClickedSideAndSixFitInOneSpace(GameTestHelper helper) {
        var player = player(helper, 10);
        try {
            var placed = new ArrayList<Direction>();
            for (var side : SIDES) {
                block(helper, C.relative(side));
                click(helper, player, C.relative(side), side.getOpposite());
                placed.add(side);
                helper.assertTrue(is(helper, C, placed.toArray(Direction[]::new)),
                        "after " + side + ": " + helper.getBlockState(C));
            }
            helper.assertTrue(held(player) == 4, "used " + (10 - held(player)));
            // The same side again takes nothing.
            click(helper, player, C.below(), Direction.UP);
            helper.assertTrue(held(player) == 4, "a seventh piece");
            wipe(helper);
            // Nothing without a surface to hold it: the side of a cable, and fibre.
            helper.setBlock(C, ModContent.COPPER_CABLE);
            block(helper, C.east().below());
            click(helper, player, C, Direction.EAST);
            helper.assertTrue(helper.getBlockState(C.east()).isAir(), "a piece on a cable's side: "
                    + helper.getBlockState(C.east()));
        } finally {
            leave(helper, player);
        }
        wipe(helper);
        helper.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void clickingAWireGoesOnAlongItsSurface(GameTestHelper helper) {
        var player = player(helper, 10);
        try {
            block(helper, C.below());
            block(helper, C.east().below());
            helper.setBlock(C, patch(Direction.DOWN));
            // Its middle: nothing to go on towards.
            click(helper, player, C, Direction.UP, 0.5, 1 / 16.0, 0.5);
            helper.assertTrue(held(player) == 10, "the middle placed something");
            click(helper, player, C, Direction.UP, 0.8, 1 / 16.0, 0.5);
            helper.assertTrue(is(helper, C.east(), Direction.DOWN), "east arm: " + helper.getBlockState(C.east()));
            // No floor to the west: nothing, rather than a piece on another side.
            click(helper, player, C, Direction.UP, 0.2, 1 / 16.0, 0.5);
            helper.assertTrue(helper.getBlockState(C.west()).isAir() && held(player) == 9, "west");
            wipe(helper);
            // Up a wall.
            block(helper, C.east());
            block(helper, C.above().east());
            helper.setBlock(C, patch(Direction.EAST));
            click(helper, player, C, Direction.WEST, 14 / 16.0, 0.85, 0.5);
            helper.assertTrue(is(helper, C.above(), Direction.EAST), "up: " + helper.getBlockState(C.above()));
            // A coloured wire goes on in its colour, and not into a space of another colour.
            wipe(helper);
            block(helper, C.below());
            block(helper, C.east().below());
            block(helper, C.east().north());
            helper.setBlock(C, patch(Direction.DOWN).setValue(CableColour.PROPERTY, CableColour.RED));
            helper.setBlock(C.east(), patch(Direction.NORTH).setValue(CableColour.PROPERTY, CableColour.BLUE));
            click(helper, player, C, Direction.EAST, 0.8, 0.5 / 16, 0.5);
            helper.assertTrue(is(helper, C.east(), Direction.NORTH), "red into blue");
            helper.setBlock(C.east(), Blocks.AIR);
            click(helper, player, C, Direction.UP, 0.8, 1 / 16.0, 0.5);
            helper.assertTrue(CableColour.of(helper.getBlockState(C.east())) == CableColour.RED, "colour not taken");
        } finally {
            leave(helper, player);
        }
        wipe(helper);
        helper.succeed();
    }

    // ---- breaking ----

    private static int dropped(GameTestHelper helper) {
        var items = helper.getLevel().getEntitiesOfClass(ItemEntity.class,
                new AABB(helper.absolutePos(C)).inflate(3.5));
        int count = items.stream().filter(e -> e.getItem().is(ModContent.PATCH_CABLE.asItem()))
                .mapToInt(e -> e.getItem().getCount()).sum();
        items.forEach(ItemEntity::discard);
        return count;
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void breakingTakesOnlyThePieceLookedAt(GameTestHelper helper) {
        var player = player(helper, 1);
        player.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY);
        try {
            dropped(helper);
            for (var creative : new boolean[] { false, true }) {
                player.setGameMode(creative ? GameType.CREATIVE : GameType.SURVIVAL);
                for (var wall : new boolean[] { false, true }) {
                    block(helper, C.below());
                    block(helper, C.east());
                    block(helper, C.above());
                    helper.setBlock(C, patch(Direction.DOWN, Direction.EAST, Direction.UP));
                    var eye = helper.absoluteVec(new Vec3(1.6, 4.4, 3.5));
                    player.moveTo(eye.x, eye.y - player.getEyeHeight(), eye.z);
                    player.lookAt(EntityAnchorArgument.Anchor.EYES, helper.absoluteVec(
                            wall ? new Vec3(3.97, 3.5, 3.5) : new Vec3(3.5, 3.02, 3.5)));
                    player.gameMode.destroyBlock(helper.absolutePos(C));
                    var left = wall ? new Direction[] { Direction.DOWN, Direction.UP }
                            : new Direction[] { Direction.EAST, Direction.UP };
                    helper.assertTrue(is(helper, C, left), "creative " + creative + " wall " + wall + ": "
                            + helper.getBlockState(C));
                    int drops = dropped(helper);
                    helper.assertTrue(drops == (creative ? 0 : 1), "creative " + creative + ": " + drops);
                    helper.assertTrue(Network.node(helper, C) != null, "gone from the network");
                    wipe(helper);
                }
                block(helper, C.below());
                helper.setBlock(C, patch(Direction.DOWN));
                player.gameMode.destroyBlock(helper.absolutePos(C));
                helper.assertTrue(helper.getBlockState(C).isAir(), "the last piece stays");
                int drops = dropped(helper);
                helper.assertTrue(drops == (creative ? 0 : 1), "last piece, creative " + creative + ": " + drops);
                wipe(helper);
            }
        } finally {
            leave(helper, player);
        }
        helper.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void aPieceFallsWithItsSurface(GameTestHelper helper) {
        dropped(helper);
        block(helper, C.below());
        block(helper, C.east());
        helper.setBlock(C, patch(Direction.DOWN, Direction.EAST));
        helper.destroyBlock(C.east());
        helper.assertTrue(is(helper, C, Direction.DOWN), "" + helper.getBlockState(C));
        helper.assertTrue(dropped(helper) == 1, "the fallen piece is gone");
        helper.destroyBlock(C.below());
        helper.assertTrue(helper.getBlockState(C).isAir(), "it floats");
        helper.assertTrue(dropped(helper) == 1, "the last fallen piece");
        helper.assertTrue(Network.node(helper, C) == null, "its node stays");
        // Several pieces fall together when the whole block is taken, by an explosion or a piston.
        block(helper, C.below());
        block(helper, C.east());
        helper.setBlock(C, patch(Direction.DOWN, Direction.EAST));
        helper.getLevel().destroyBlock(helper.absolutePos(C), true);
        helper.assertTrue(dropped(helper) == 2, "not one item for each piece");
        wipe(helper);
        helper.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void turnedAndMirroredWithAStructure(GameTestHelper helper) {
        var state = patch(Direction.DOWN, Direction.NORTH, Direction.EAST);
        helper.assertTrue(state.rotate(Rotation.CLOCKWISE_90)
                == patch(Direction.DOWN, Direction.EAST, Direction.SOUTH), "" + state.rotate(Rotation.CLOCKWISE_90));
        helper.assertTrue(state.mirror(Mirror.FRONT_BACK) == patch(Direction.DOWN, Direction.NORTH, Direction.WEST),
                "" + state.mirror(Mirror.FRONT_BACK));
        helper.succeed();
    }

    // ---- saved states ----

    private static BlockState saved(String sides) {
        var tag = new CompoundTag();
        tag.putString("Name", "trunkline:patch_cable");
        var properties = new CompoundTag();
        properties.putString("sides", sides);
        properties.putString("waterlogged", "false");
        tag.put("Properties", properties);
        return NbtUtils.readBlockState(BuiltInRegistries.BLOCK.asLookup(), tag);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void aSavedSideIsReadAsThatPiece(GameTestHelper helper) {
        for (var side : SIDES) {
            var state = saved(side.getName());
            helper.assertTrue(state == patch(side), side + ": " + state);
        }
        helper.assertTrue(saved("down_east") == patch(Direction.DOWN, Direction.EAST), "two pieces");
        helper.succeed();
    }

    // ---- a real network ----

    /** A computer to a router over floor, wall and ceiling; breaking the wall piece cuts it. */
    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = LuaPacing.TIMEOUT_TICKS)
    public void aComputerReachesARouterOverFloorWallAndCeiling(GameTestHelper helper) {
        var computer = new BlockPos(0, 2, 1);
        var nic = new BlockPos(1, 2, 1);
        var router = new BlockPos(1, 4, 1);
        var wall = new BlockPos(3, 3, 1);
        for (int x = 2; x <= 3; x++) {
            block(helper, new BlockPos(x, 1, 1));
            block(helper, new BlockPos(x, 5, 1));
        }
        for (int y = 2; y <= 4; y++) block(helper, new BlockPos(4, y, 1));
        helper.setBlock(nic, ModContent.NETWORK_INTERFACE);
        helper.setBlock(router, ModContent.ROUTER);
        Devices.plainRouter(helper, router);
        helper.setBlock(new BlockPos(2, 2, 1), patch(Direction.DOWN));
        helper.setBlock(new BlockPos(3, 2, 1), patch(Direction.DOWN, Direction.EAST));
        helper.setBlock(wall, patch(Direction.EAST));
        helper.setBlock(new BlockPos(3, 4, 1), patch(Direction.EAST, Direction.UP));
        helper.setBlock(new BlockPos(2, 4, 1), patch(Direction.UP));
        var engine = Network.engine(helper);
        engine.settle();
        var segment = engine.topology().segmentOf(PortRef.device(Network.pos(helper, nic)));
        helper.assertTrue(segment != null && segment == engine.topology()
                .segmentOf(new PortRef(Network.pos(helper, router), Direction.EAST.ordinal())), "not one network");
        TestComputers.boot(helper, computer, """
                local function report()
                  local eth = trunkline.interfaces().eth0
                  if not (eth and eth.address and eth.gateway) then return 'waiting' end
                  local id, code = trunkline.ping(eth.gateway)
                  if not id then return 'down:' .. code end
                  while true do
                    local _, got, ok, result = os.pullEvent('trunkline_ping')
                    if got == id then return ok and 'up' or 'down:' .. result end
                  end
                end
                while true do local ok, r = pcall(report) os.setComputerLabel(tostring(r)) sleep(0.25) end""");
        helper.startSequence()
                .thenWaitUntil(LuaPacing.paced(() -> Network.expectLabel(helper, computer, "up")))
                .thenExecute(() -> helper.destroyBlock(wall))
                .thenWaitUntil(LuaPacing.paced(() -> helper.assertTrue(
                        !TestComputers.label(helper, computer).equals("up"), "still up")))
                .thenExecute(() -> helper.setBlock(wall, patch(Direction.EAST)))
                .thenWaitUntil(LuaPacing.paced(() -> Network.expectLabel(helper, computer, "up")))
                .thenExecute(() -> {
                    helper.setBlock(computer, Blocks.AIR);
                    wipe(helper);
                })
                .thenSucceed();
    }
}
