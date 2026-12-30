package dev.trunkline.gametest;

import static dev.trunkline.gametest.GameTests.EMPTY_STRUCTURE;

import dev.trunkline.core.graph.Medium;
import dev.trunkline.core.graph.NodeKind;
import dev.trunkline.mod.ModContent;
import dev.trunkline.mod.block.AccessPointBlock;
import dev.trunkline.mod.block.CableShapes;
import dev.trunkline.mod.block.NetworkBlock;
import dev.trunkline.mod.block.Shapes4;
import dev.trunkline.mod.block.PatchCableBlock;
import dev.trunkline.mod.block.PatchShapes;
import dev.trunkline.mod.block.PhoneBlock;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.PipeBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

/** The patch cable, the plugs of all cables and the mounted access point. */
public final class CableGameTests {
    private static final BlockPos CENTRE = new BlockPos(3, 3, 3);

    private static List<CableShapes.Piece> pieces(GameTestHelper helper, BlockPos pos) {
        var level = helper.getLevel();
        var at = helper.absolutePos(pos);
        var state = level.getBlockState(at);
        return state.getBlock() instanceof PatchCableBlock ? PatchShapes.pieces(level, at, state)
                : CableShapes.plugs(level, at, state);
    }

    private static BlockState patch(Direction face) {
        return ((PatchCableBlock) ModContent.PATCH_CABLE).on(face);
    }

    /** Every pair of surfaces in two neighbouring spaces: a join is drawn exactly when there is a link. */
    @GameTest(template = EMPTY_STRUCTURE)
    public void patchCablesMeetOnEveryPairOfSurfaces(GameTestHelper helper) {
        for (var side : Direction.values()) {
            var other = CENTRE.relative(side);
            for (var mine : Direction.values()) {
                for (var theirs : Direction.values()) {
                    helper.setBlock(CENTRE, patch(mine));
                    helper.setBlock(other, patch(theirs));
                    var level = helper.getLevel();
                    var here = helper.absolutePos(CENTRE);
                    boolean linked = !PatchShapes.links(level, here, level.getBlockState(here)).isEmpty();
                    // What one draws touches what the other draws at the border between them.
                    var step = new net.minecraft.world.phys.Vec3(side.getStepX() * 16, side.getStepY() * 16,
                            side.getStepZ() * 16);
                    boolean drawn = pieces(helper, CENTRE).stream().anyMatch(a -> pieces(helper, other).stream()
                            .anyMatch(b -> a.box().inflate(0.01).intersects(b.box().move(step))));
                    var what = mine + " to " + theirs + " towards " + side;
                    helper.assertTrue(linked == (mine == theirs && mine.getAxis() != side.getAxis()), "link " + what);
                    helper.assertTrue(linked == drawn, "drawn " + drawn + " but linked " + linked + ": " + what);
                }
            }
            Network.clear(helper, CENTRE, other);
        }
        helper.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void everyCableReachesTheBodyOfADevice(GameTestHelper helper) {
        var devices = new java.util.ArrayList<BlockState>(List.of(ModContent.ROUTER.defaultBlockState(),
                ModContent.RADIO_TOWER.defaultBlockState()));
        for (var facing : Direction.Plane.HORIZONTAL) {
            devices.add(ModContent.PHONE.defaultBlockState().setValue(PhoneBlock.FACING, facing));
            devices.add(ModContent.FAX_MACHINE.defaultBlockState().setValue(PhoneBlock.FACING, facing));
        }
        for (var face : Direction.values()) {
            devices.add(ModContent.ACCESS_POINT.defaultBlockState().setValue(AccessPointBlock.FACE, face));
        }
        var cables = new java.util.ArrayList<BlockState>(List.of(ModContent.COPPER_CABLE.defaultBlockState(),
                ModContent.FIBER_CABLE.defaultBlockState()));
        for (var face : Direction.values()) cables.add(patch(face));
        for (var side : Direction.values()) {
            var beside = CENTRE.relative(side);
            for (var device : devices) {
                // The body as the cable sees it: the fax machine's front is its output tray, not its base.
                var block = (NetworkBlock) device.getBlock();
                var body = block.body(device, side.getOpposite())
                        .move(side.getStepX() * 16, side.getStepY() * 16, side.getStepZ() * 16).inflate(0.01);
                // What is drawn there: the tray's lip (fax_machine.json) at the front edge, from 1.25 to 2.5 up.
                var lip = device.is(ModContent.FAX_MACHINE)
                        && side.getOpposite() == device.getValue(PhoneBlock.FACING)
                        ? Shapes4.turn(new AABB(3, 1.25, 0, 13, 2.5, 4), side.getOpposite())
                                .move(side.getStepX() * 16, side.getStepY() * 16, side.getStepZ() * 16).inflate(0.01)
                        : null;
                for (var cable : cables) {
                    // A patch cable links along its own surface and into what it lies on: not to what it faces.
                    if (cable.is(ModContent.PATCH_CABLE) && PatchCableBlock.has(cable, side.getOpposite())) {
                        continue;
                    }
                    // Nor does it lie on a machine which gives it nothing to hold on to: it would fall.
                    if (cable.is(ModContent.PATCH_CABLE) && PatchCableBlock.has(cable, side)
                            && !device.isFaceSturdy(helper.getLevel(), helper.absolutePos(beside),
                                    side.getOpposite())) {
                        continue;
                    }
                    // The cable first, then the device, as commands may do; then the other way round.
                    helper.setBlock(CENTRE, cable);
                    helper.setBlock(beside, device);
                    var late = pieces(helper, CENTRE);
                    Network.clear(helper, CENTRE);
                    helper.setBlock(CENTRE, cable);
                    var early = pieces(helper, CENTRE);
                    var what = cable + " " + side + " of " + device;
                    helper.assertTrue(late.equals(early), "order matters for " + what);
                    helper.assertTrue(early.stream().anyMatch(p -> p.box().intersects(body)), "does not reach: " + what);
                    helper.assertTrue(lip == null || early.stream().anyMatch(p -> p.box().intersects(lip)),
                            "does not meet the output tray: " + what);
                    Network.clear(helper, CENTRE, beside);
                }
            }
        }
        helper.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void patchCableJoinsCopperOnly(GameTestHelper helper) {
        var pos = new BlockPos(2, 2, 2);
        helper.setBlock(pos, ModContent.PATCH_CABLE);
        helper.setBlock(pos.east(), ModContent.COPPER_CABLE);
        helper.setBlock(pos.west(), ModContent.FIBER_CABLE);
        helper.setBlock(pos.south(), ModContent.TOWER_MAST);
        var node = Network.node(helper, pos);
        helper.assertTrue(node != null && node.kind() == NodeKind.CABLE && node.medium() == Medium.COPPER, "" + node);
        var level = helper.getLevel();
        var at = helper.absolutePos(pos);
        var linked = PatchShapes.links(level, at, level.getBlockState(at)).stream()
                .map(link -> link.toward().name()).toList();
        helper.assertTrue(linked.equals(List.of("EAST")), "links " + linked);
        helper.assertTrue(helper.getBlockState(pos.east()).getValue(PipeBlock.WEST), "copper has no arm to patch");
        helper.assertTrue(!helper.getBlockState(pos.west()).getValue(PipeBlock.EAST), "fibre has an arm to patch");
        // A command putting a cable where one already is leaves it joined.
        helper.setBlock(pos.east(), ModContent.COPPER_CABLE);
        helper.assertTrue(helper.getBlockState(pos.east()).getValue(PipeBlock.WEST), "arm lost on replacing");
        // A wall beside it which holds nothing of it may come and go.
        helper.setBlock(pos.below(), Blocks.STONE);
        helper.setBlock(pos.north(), Blocks.STONE);
        helper.setBlock(pos.north(), Blocks.AIR);
        helper.assertTrue(helper.getBlockState(pos).is(ModContent.PATCH_CABLE), "lost");
        Network.clear(helper, pos, pos.below(), pos.east(), pos.west(), pos.south());
        helper.assertTrue(Network.node(helper, pos) == null, "node left behind");
        helper.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = LuaPacing.TIMEOUT_TICKS)
    public void devicesAreReachedThroughPatchCableUpAWall(GameTestHelper helper) {
        var left = new BlockPos(0, 2, 1);
        var leftNic = new BlockPos(1, 2, 1);
        var floor = new BlockPos(2, 2, 1);
        var corner = new BlockPos(3, 2, 1);
        var wall = new BlockPos(3, 3, 1);
        var top = new BlockPos(3, 4, 1);
        var along = new BlockPos(2, 4, 1);
        var rightNic = new BlockPos(1, 4, 1);
        var right = new BlockPos(0, 4, 1);
        var stone = List.of(floor.below(), corner.below(), floor.above(3), corner.above(3), corner.east(),
                wall.east(), top.east());
        for (var pos : stone) helper.setBlock(pos, Blocks.STONE);
        helper.setBlock(leftNic, ModContent.NETWORK_INTERFACE);
        helper.setBlock(floor, patch(Direction.DOWN));
        helper.setBlock(corner, ((PatchCableBlock) ModContent.PATCH_CABLE).on(Direction.DOWN, Direction.EAST));
        helper.setBlock(wall, patch(Direction.EAST));
        helper.setBlock(top, ((PatchCableBlock) ModContent.PATCH_CABLE).on(Direction.EAST, Direction.UP));
        helper.setBlock(along, patch(Direction.UP));
        helper.setBlock(rightNic, ModContent.NETWORK_INTERFACE);
        var address = "while not trunkline.configure('eth0', { mode = 'static', address = '10.9.3.%d/24' }) do "
                + "sleep(0.1) end\n";
        var loop = """
                while true do
                  local ok, result = pcall(report)
                  os.setComputerLabel(ok and result or ('error: ' .. tostring(result)))
                  sleep(0.5)
                end""";
        TestComputers.boot(helper, left, address.formatted(1) + "local function report() return 'ready' end\n" + loop);
        TestComputers.boot(helper, right, address.formatted(2) + """
                local function report()
                  local id, code = trunkline.ping('10.9.3.1')
                  if not id then return 'down:' .. code end
                  while true do
                    local _, got, ok, result = os.pullEvent('trunkline_ping')
                    if got == id then return ok and 'up' or 'down:' .. result end
                  end
                end
                """ + loop);

        helper.startSequence()
                .thenWaitUntil(LuaPacing.paced(() -> Network.expectLabel(helper, right, "up")))
                .thenExecute(() -> helper.destroyBlock(wall))
                .thenWaitUntil(LuaPacing.paced(() -> {
                    var label = TestComputers.label(helper, right);
                    helper.assertTrue(label.startsWith("down:"), "still '" + label + "'");
                }))
                .thenExecute(() -> helper.setBlock(wall, patch(Direction.EAST)))
                .thenWaitUntil(LuaPacing.paced(() -> Network.expectLabel(helper, right, "up")))
                .thenExecute(() -> {
                    Network.clear(helper, left, leftNic, floor, corner, wall, top, along, rightNic, right);
                    stone.forEach(pos -> Network.clear(helper, pos));
                })
                .thenSucceed();
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void accessPointMountsOnTheClickedSurface(GameTestHelper helper) {
        var support = new BlockPos(3, 3, 3);
        helper.setBlock(support, Blocks.STONE);
        var player = helper.makeMockServerPlayerInLevel();
        try {
            for (var side : Direction.values()) {
                var stack = new ItemStack(ModContent.ACCESS_POINT);
                player.setItemInHand(InteractionHand.MAIN_HAND, stack);
                var target = helper.absolutePos(support);
                var hit = new BlockHitResult(Vec3.atCenterOf(target), side, target, false);
                stack.useOn(new UseOnContext(player, InteractionHand.MAIN_HAND, hit));
                var state = helper.getBlockState(support.relative(side));
                helper.assertTrue(state.is(ModContent.ACCESS_POINT)
                        && state.getValue(AccessPointBlock.FACE) == side.getOpposite(), side + ": " + state);
                var at = helper.absolutePos(support.relative(side));
                var outline = state.getShape(helper.getLevel(), at).bounds();
                var body = ((NetworkBlock) state.getBlock()).body(state);
                var pixels = new AABB(outline.minX * 16, outline.minY * 16, outline.minZ * 16,
                        outline.maxX * 16, outline.maxY * 16, outline.maxZ * 16);
                // On the floor the antennas stand above the body.
                helper.assertTrue(side == Direction.UP
                        ? pixels.minY == body.minY && pixels.maxY > body.maxY : pixels.equals(body),
                        side + ": outline " + pixels + ", body " + body);
                Network.clear(helper, support.relative(side));
            }
        } finally {
            helper.getLevel().getServer().getPlayerList().remove(player);
        }
        Network.clear(helper, support);
        helper.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void anAccessPointSavedBeforeStaysOnTheFloor(GameTestHelper helper) {
        var saved = new CompoundTag();
        saved.putString("Name", "trunkline:access_point");
        var state = NbtUtils.readBlockState(BuiltInRegistries.BLOCK.asLookup(), saved);
        helper.assertTrue(state.is(ModContent.ACCESS_POINT) && state.getValue(AccessPointBlock.FACE) == Direction.DOWN,
                "" + state);
        helper.succeed();
    }
}
