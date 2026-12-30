package dev.trunkline.gametest;

import static dev.trunkline.gametest.GameTests.EMPTY_STRUCTURE;

import dev.trunkline.core.addr.Cidr;
import dev.trunkline.mod.ModContent;
import dev.trunkline.mod.block.DeviceStates;
import dev.trunkline.mod.block.Lights;
import dev.trunkline.mod.relay.NetworkRelayBlockEntity;
import dev.trunkline.mod.lamp.SignalLampBlockEntity;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import dev.trunkline.core.host.HostStack;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Vec3i;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.piston.PistonBaseBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.DirectionProperty;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;

/** Every block of the mod through what the game does to blocks: water, pistons, saving, structures, comparators. */
public final class BlockTableGameTests {
    private static final BlockPos AT = new BlockPos(2, 2, 2);
    private static final BlockPos TO = new BlockPos(5, 2, 5);

    private static void clear(GameTestHelper helper, BlockPos... positions) {
        for (var pos : positions) Network.clear(helper, pos);
    }

    /** A floor under it, so that whatever wants a surface has one. */
    private static BlockState set(GameTestHelper helper, BlockPos pos, Block block) {
        helper.setBlock(pos.below(), Blocks.STONE);
        helper.setBlock(pos, block);
        return helper.getBlockState(pos);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void savedAndLoadedEveryBlockEntityIsTheSame(GameTestHelper helper) {
        var wrong = new ArrayList<String>();
        var level = helper.getLevel();
        for (var block : ModContent.blocks()) {
            var state = set(helper, AT, block);
            var entity = level.getBlockEntity(helper.absolutePos(AT));
            if (block instanceof EntityBlock != (entity != null)) wrong.add("no block entity: " + block);
            if (entity != null) {
                var saved = entity.saveWithFullMetadata(level.registryAccess());
                var again = BlockEntity.loadStatic(helper.absolutePos(AT), state, saved, level.registryAccess());
                if (again == null || !again.saveWithFullMetadata(level.registryAccess()).equals(saved)) {
                    wrong.add("not as saved: " + block);
                }
            }
            clear(helper, AT);
        }
        helper.assertTrue(wrong.isEmpty(), String.join(", ", wrong));
        helper.succeed();
    }

    /**
     * A structure block, turned and mirrored: what has a direction turns with the structure, and nothing is lost on
     * the way.
     */
    @GameTest(template = EMPTY_STRUCTURE)
    public void structuresTurnAndMirrorEveryBlock(GameTestHelper helper) {
        var wrong = new ArrayList<String>();
        var level = helper.getLevel();
        for (var block : ModContent.blocks()) {
            var usual = set(helper, AT, block);
            var directions = usual.getProperties().stream()
                    .filter(p -> p instanceof DirectionProperty d && d.getPossibleValues().contains(Direction.EAST))
                    .map(p -> (DirectionProperty) p).toList();
            // One at a time: an access point on a wall has no use for the way it would face on a floor.
            for (var facing : directions) {
                var state = usual.setValue(facing, Direction.EAST);
                level.setBlock(helper.absolutePos(AT), state, Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE);
                var template = new StructureTemplate();
                template.fillFromWorld(level, helper.absolutePos(AT), new Vec3i(1, 1, 1), false, null);
                for (var mirror : Mirror.values()) {
                    for (var rotation : Rotation.values()) {
                        helper.setBlock(TO.below(), Blocks.STONE);
                        var settings = new StructurePlaceSettings().setMirror(mirror).setRotation(rotation);
                        template.placeInWorld(level, helper.absolutePos(TO), helper.absolutePos(TO), settings,
                                RandomSource.create(1), Block.UPDATE_CLIENTS);
                        var placed = helper.getBlockState(TO);
                        var expected = rotation.rotate(mirror.mirror(Direction.EAST));
                        if (!placed.is(block)) wrong.add(block + " is gone after " + mirror + " " + rotation);
                        else if (placed.getValue(facing) != expected) {
                            wrong.add(block + " " + facing.getName() + " is " + placed.getValue(facing) + " after "
                                    + mirror + " " + rotation);
                        }
                        clear(helper, TO);
                    }
                }
            }
            clear(helper, AT);
        }
        helper.assertTrue(wrong.isEmpty(), String.join(", ", wrong));
        helper.succeed();
    }

    /** Devices hold settings and stay where they are; cables and masts hold nothing and may be moved. */
    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 400)
    public void pistonsMoveNoDevice(GameTestHelper helper) {
        var blocks = ModContent.blocks().stream().filter(b -> b instanceof EntityBlock).toList();
        var piston = AT.west();
        var sequence = helper.startSequence();
        for (var block : blocks) {
            sequence = sequence.thenExecute(() -> {
                set(helper, AT, block);
                helper.setBlock(piston, Blocks.PISTON.defaultBlockState().setValue(PistonBaseBlock.FACING,
                        Direction.EAST));
                helper.setBlock(piston.west(), Blocks.REDSTONE_BLOCK);
            }).thenExecuteAfter(8, () -> {
                helper.assertBlockPresent(block, AT);
                helper.assertTrue(!helper.getBlockState(piston).getValue(PistonBaseBlock.EXTENDED),
                        "a piston moved " + block);
                clear(helper, piston.west(), piston, AT);
            });
        }
        sequence.thenSucceed();
    }

    /** Water poured beside and above takes nothing away which was set up. */
    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 100)
    public void waterWashesNoDeviceAway(GameTestHelper helper) {
        List<Block> blocks = ModContent.blocks().stream().filter(b -> b instanceof EntityBlock).toList();
        var places = new ArrayList<BlockPos>();
        for (int i = 0; i < blocks.size(); i++) {
            var pos = new BlockPos(i % 4 * 2, 2, 1 + i / 4 * 2);
            places.add(pos);
            set(helper, pos, blocks.get(i));
        }
        for (var pos : places) helper.setBlock(pos.above(), Blocks.WATER);
        helper.runAfterDelay(40, () -> {
            var washed = new ArrayList<Block>();
            for (int i = 0; i < blocks.size(); i++) {
                if (!helper.getBlockState(places.get(i)).is(blocks.get(i))) washed.add(blocks.get(i));
            }
            helper.assertTrue(washed.isEmpty(), "washed away: " + washed);
            for (var pos : places) {
                helper.setBlock(pos.above(), Blocks.AIR);
                clear(helper, pos);
            }
            helper.succeed();
        });
    }

    /**
     * What a comparator reads: a device by its light (off 0, setup 4, idle and busy 8, fault 15), a phone by its
     * call, a fax machine by the pages in its tray and a locker by its slots in use; the signal lamp, the tower
     * mast and the cables give nothing.
     */
    @GameTest(template = EMPTY_STRUCTURE)
    public void comparatorsReadWhatIsDocumented(GameTestHelper helper) {
        var wrong = new ArrayList<String>();
        var none = List.of(ModContent.COPPER_CABLE, ModContent.FIBER_CABLE, ModContent.PATCH_CABLE,
                ModContent.TOWER_MAST, ModContent.SIGNAL_LAMP);
        var other = List.of(ModContent.PHONE, ModContent.FAX_MACHINE, ModContent.LOCKER);
        for (var block : ModContent.blocks()) {
            var state = set(helper, AT, block);
            if (none.contains(block)) {
                if (state.hasAnalogOutputSignal()) wrong.add(block + " gives a signal");
            } else if (!state.hasAnalogOutputSignal()) {
                wrong.add(block + " gives no signal");
            } else if (!other.contains(block)) {
                for (var light : Lights.values()) {
                    int read = state.setValue(Lights.PROPERTY, light)
                            .getAnalogOutputSignal(helper.getLevel(), helper.absolutePos(AT));
                    int documented = switch (light) {
                        case OFF -> 0;
                        case SETUP -> 4;
                        case IDLE, BUSY -> 8;
                        case FAULT -> 15;
                    };
                    if (read != documented) wrong.add(block + " reads " + read + " while " + light);
                }
            }
            clear(helper, AT);
        }
        var phone = set(helper, AT, ModContent.PHONE);
        int missed = phone.setValue(DeviceStates.NOTICE, true)
                .getAnalogOutputSignal(helper.getLevel(), helper.absolutePos(AT));
        if (missed != 5) wrong.add("a phone with a missed call reads " + missed);
        clear(helper, AT);
        helper.assertTrue(wrong.isEmpty(), String.join(", ", wrong));
        helper.succeed();
    }

    /** The relay with its key over a cable: all six sides out and in; another key gets nothing. */
    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = LuaPacing.TIMEOUT_TICKS)
    public void theRelayObeysItsKeyOverTheNetworkOnEverySide(GameTestHelper helper) {
        var owner = Players.join(helper, "relay-owner", new BlockPos(1, 2, 4));
        var computer = new BlockPos(0, 2, 2);
        var nic = computer.east();
        var cable = nic.east();
        var at = cable.east();
        helper.setBlock(nic, ModContent.NETWORK_INTERFACE);
        helper.setBlock(cable, ModContent.COPPER_CABLE);
        Devices.place(helper, at, ModContent.NETWORK_RELAY, owner);
        Network.engine(helper).builtinHost(Network.pos(helper, at))
                .configureStatic("eth0", Cidr.parse("10.7.0.9/24"), null, List.of());
        var relay = (NetworkRelayBlockEntity) helper.getLevel().getBlockEntity(helper.absolutePos(at));
        relay.newKey();
        TestComputers.boot(helper, computer, "computer_advanced", """
                local ok, err = pcall(function()
                  while not trunkline.configure("eth0", { mode = "static", address = "10.7.0.1/24" }) do
                    sleep(0.2)
                  end
                  local relays = require("trunkline.relay")
                  local stranger = assert(relays.open("10.7.0.9", "NOTTHEKEYNOTTHEKEY23"))
                  local nothing, why = stranger.output("top", 15)
                  assert(nothing == nil and why == "denied", "stranger: " .. tostring(why))
                  local r = assert(relays.open("10.7.0.9", "%s"))
                  local status, reason
                  for _ = 1, 20 do
                    status, reason = r.status()
                    if status then break end
                    sleep(0.5)
                  end
                  assert(status, tostring(reason))
                  for n, side in ipairs(relays.SIDES) do
                    assert(r.output(side, n + 1) == n + 1, "set " .. side)
                    assert(r.output(side) == n + 1, "read " .. side)
                    assert(r.input(side) ~= nil, "input of " .. side)
                  end
                  assert(select(2, r.output("north", 1)) == "invalid")
                  assert(select(2, r.output("top", 16)) == "invalid")
                  assert(r.name("gate") == "gate")
                  os.setComputerLabel("set")
                end)
                if not ok then os.setComputerLabel(tostring(err)) end
                """.formatted(relay.key()));
        helper.startSequence()
                .thenWaitUntil(LuaPacing.paced(() -> Network.expectLabel(helper, computer, "set")))
                .thenExecute(() -> {
                    var names = List.of("top", "bottom", "front", "back", "left", "right");
                    for (int i = 0; i < names.size(); i++) {
                        var side = relay.side(names.get(i));
                        // The neighbour on a side asks towards the relay.
                        int power = helper.getLevel().getSignal(helper.absolutePos(at), side.getOpposite());
                        helper.assertTrue(power == i + 2, names.get(i) + " gives " + power);
                    }
                    owner.leave();
                    Network.clear(helper, computer, nic, cable, at);
                })
                .thenSucceed();
    }

    /** The lamp: a computer beside it sets it; dye and shears are its owner's. */
    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = LuaPacing.TIMEOUT_TICKS)
    public void theSignalLampTakesAProgramAndTheOwnersDye(GameTestHelper helper) {
        var owner = Players.join(helper, "lamp-owner", new BlockPos(1, 2, 4));
        var stranger = Players.join(helper, "lamp-other", new BlockPos(3, 2, 4));
        owner.setGameMode(GameType.SURVIVAL);
        stranger.setGameMode(GameType.SURVIVAL);
        var computer = new BlockPos(1, 2, 2);
        var at = computer.east();
        helper.setBlock(at.below(), Blocks.STONE);
        helper.setBlock(at, ModContent.SIGNAL_LAMP);
        ModContent.SIGNAL_LAMP.setPlacedBy(helper.getLevel(), helper.absolutePos(at), helper.getBlockState(at), owner,
                new ItemStack(ModContent.SIGNAL_LAMP));
        var lamp = (SignalLampBlockEntity) helper.getLevel().getBlockEntity(helper.absolutePos(at));
        TestComputers.boot(helper, computer, "computer_advanced", """
                local ok, err = pcall(function()
                  local lamp = assert(peripheral.find("trunkline_lamp"))
                  assert(lamp.info().copying)
                  for _, pattern in ipairs({ "steady", "blink", "pulse", "alarm", "off" }) do
                    assert(lamp.set({ pattern = pattern }))
                    assert(lamp.info().pattern == pattern, pattern)
                  end
                  assert(lamp.set({ rgb = 0x3366FF, pattern = "blink", name = "Door" }))
                  local i = lamp.info()
                  assert(i.rgb == 0x3366FF and i.name == "Door" and not i.copying)
                  assert(not pcall(lamp.set, { pattern = "disco" }))
                  assert(not pcall(lamp.set, { rgb = 0x1000000 }))
                  assert(not pcall(lamp.set, { colour = 1 }))
                  assert(lamp.clear() and lamp.info().copying)
                  os.setComputerLabel("set")
                end)
                if not ok then os.setComputerLabel(tostring(err)) end
                """);
        helper.startSequence()
                .thenWaitUntil(LuaPacing.paced(() -> Network.expectLabel(helper, computer, "set")))
                .thenExecute(() -> {
                    use(helper, stranger, new ItemStack(Items.RED_DYE, 2), at);
                    helper.assertTrue(!lamp.manual(), "a stranger dyed it");
                    var dye = new ItemStack(Items.RED_DYE, 2);
                    use(helper, owner, dye, at);
                    helper.assertTrue(lamp.manual() && dye.getCount() == 1, "the owner's dye: " + dye);
                    use(helper, stranger, new ItemStack(Items.SHEARS), at);
                    helper.assertTrue(lamp.manual(), "a stranger sheared it");
                    use(helper, owner, new ItemStack(Items.SHEARS), at);
                    helper.assertTrue(!lamp.manual(), "shears give it back to the device");
                    owner.leave();
                    stranger.leave();
                    Network.clear(helper, computer, at);
                })
                .thenSucceed();
    }

    private static void use(GameTestHelper helper, ServerPlayer player, ItemStack stack, BlockPos pos) {
        var at = helper.absolutePos(pos);
        player.setItemInHand(InteractionHand.MAIN_HAND, stack);
        helper.getLevel().getBlockState(at).useItemOn(stack, helper.getLevel(), player, InteractionHand.MAIN_HAND,
                new BlockHitResult(Vec3.atCenterOf(at), Direction.UP, at, false));
    }

    /** A computer beside a cable tap: nothing without the password, then the packets which passed. */
    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = LuaPacing.TIMEOUT_TICKS)
    public void aProgramReadsItsCableTap(GameTestHelper helper) {
        var owner = Players.join(helper, "tap-owner", new BlockPos(1, 2, 5));
        var router = new BlockPos(1, 2, 3);
        var tap = router.east(2).south();
        var computer = tap.east();
        Devices.place(helper, router, ModContent.ROUTER, owner);
        for (int i = 1; i <= 3; i++) helper.setBlock(router.east(i), ModContent.COPPER_CABLE);
        Devices.place(helper, tap, ModContent.CABLE_TAP, owner);
        var engine = Network.engine(helper);
        var hosts = new ArrayList<HostStack>();
        for (int i = 0; i < 2; i++) {
            var nic = router.east(1 + 2 * i).north();
            helper.setBlock(nic, ModContent.NETWORK_INTERFACE);
            engine.attachNic(9401 + i, "eth0", Network.pos(helper, nic));
            hosts.add(engine.host(9401 + i));
        }
        engine.setDevicePassword(Network.pos(helper, tap), "pw".getBytes(StandardCharsets.UTF_8));
        TestComputers.boot(helper, computer, "computer_advanced", """
                local ok, err = pcall(function()
                  local tap = assert(peripheral.find("trunkline_tap"))
                  local done, code = tap.start()
                  assert(done == nil and code == "denied", tostring(code))
                  assert(tap.unlock("pw"))
                  assert(tap.start({ proto = "icmp" }))
                  os.setComputerLabel("running")
                  local packet
                  repeat sleep(0.2) packet = tap.read() until packet
                  assert(packet.proto == "icmp" and packet.src and packet.dst, textutils.serialise(packet))
                  assert(select(2, tap.start({ proto = "smoke" })) == "invalid")
                  assert(tap.stop())
                  os.setComputerLabel("read")
                end)
                if not ok then os.setComputerLabel(tostring(err)) end
                """);
        helper.startSequence()
                .thenWaitUntil(LuaPacing.paced(() -> Network.expectLabel(helper, computer, "running")))
                .thenWaitUntil(() -> helper.assertTrue(hosts.stream()
                        .allMatch(h -> h.interfaces().getFirst().address() != null), "no addresses yet"))
                .thenExecute(() -> hosts.get(0).ping(hosts.get(1).interfaces().getFirst().address().address(), 16))
                .thenWaitUntil(LuaPacing.paced(() -> Network.expectLabel(helper, computer, "read")))
                .thenExecute(() -> {
                    owner.leave();
                    engine.detachNic(9401, "eth0");
                    engine.detachNic(9402, "eth0");
                    Network.clear(helper, router, router.east(), router.east(2), router.east(3), tap, computer,
                            router.east().north(), router.east(3).north());
                })
                .thenSucceed();
    }

    /** A cabled interface with nothing running beside it is told apart from a network with nothing on it. */
    @GameTest(template = EMPTY_STRUCTURE)
    public void aRouterKnowsOfAnInterfaceWithoutARunningComputer(GameTestHelper helper) {
        var router = new BlockPos(1, 2, 3);
        var nic = router.east(2);
        helper.setBlock(router, ModContent.ROUTER);
        helper.setBlock(router.east(), ModContent.COPPER_CABLE);
        var engine = Network.engine(helper);
        helper.assertTrue(!engine.idleInterface(Network.pos(helper, router)), "nothing is cabled yet");
        helper.setBlock(nic, ModContent.NETWORK_INTERFACE);
        helper.assertTrue(engine.idleInterface(Network.pos(helper, router)), "the interface was not seen");
        engine.attachNic(9501, "eth0", Network.pos(helper, nic));
        helper.assertTrue(!engine.idleInterface(Network.pos(helper, router)), "its computer runs");
        engine.detachNic(9501, "eth0");
        Network.clear(helper, router, router.east(), nic);
        helper.succeed();
    }
}
