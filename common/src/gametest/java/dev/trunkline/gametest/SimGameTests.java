package dev.trunkline.gametest;

import static dev.trunkline.gametest.GameTests.EMPTY_STRUCTURE;

import dev.trunkline.core.phone.PhoneConfig;
import dev.trunkline.core.phone.PhoneState;
import dev.trunkline.mod.ModContent;
import dev.trunkline.mod.cell.CellService;
import dev.trunkline.mod.cell.CellphoneItem;
import dev.trunkline.mod.cell.SimCardItem;
import dev.trunkline.mod.cell.SimSetup;
import dev.trunkline.mod.cell.Sims;
import dev.trunkline.mod.gui.phone.page.SimAction;
import dev.trunkline.mod.gui.phone.page.SimView;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.SlotAccess;
import net.minecraft.world.inventory.ClickAction;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;

/**
 * SIM cards written by the shipped {@code trunkline.sim} in a real disk drive beside a computer running
 * {@code pbxd}, and put into cellphones by hand and in the inventory.
 */
public final class SimGameTests {
    private static final BlockPos ROUTER = new BlockPos(3, 2, 2);
    private static final BlockPos AP = new BlockPos(2, 2, 2);
    private static final BlockPos CABLE = new BlockPos(4, 2, 2);
    private static final BlockPos NIC = new BlockPos(5, 2, 2);
    private static final BlockPos COMPUTER = new BlockPos(6, 2, 2);
    private static final BlockPos DRIVE = new BlockPos(6, 2, 3);
    private static final String SSID = "sim-gt";
    private static final String KEY = "open-sesame";

    private static final String SERVER = """
            local ok, problem = pcall(function()
              repeat
                local nic = trunkline.interfaces().eth0
                sleep(0.2)
              until nic and nic.address
              -- The exchange is a package (examples/exchange), not part of the jar.
              if not fs.exists('/pkg/exchange') then fs.copy('/rom/trunkline-test/exchange', '/pkg/exchange') end
              shell.setAlias('pbxd', '/pkg/exchange/pbxd.lua')
              assert(shell.run('pbxd', 'init', '--signup', 'on'))
              package.path = '/pkg/exchange/?.lua;' .. package.path
              local sim = require('pbx.sim')
              local function writer()
                sleep(1)
                local side = assert(sim.findDrive())
                local first = assert(sim.write(side, { number = '205', name = 'Alice',
                  wifi = { { name = 'sim-gt', password = 'open-sesame' } }, home = 'https://town.craft',
                  contacts = { { name = 'Shop', number = '100' } } }))
                local shown = assert(sim.read(side))
                assert(shown.number == '205' and shown.wifi[1] == 'sim-gt' and shown.password == nil)
                os.setComputerLabel('first ' .. first)
                while disk.isPresent(side) do sleep(0.2) end
                while not disk.isPresent(side) do sleep(0.2) end
                local second = assert(sim.write(side, { wifi = { { name = 'sim-gt' } } }))
                os.setComputerLabel('second ' .. second)
              end
              parallel.waitForAll(function() shell.run('pbxd') end, writer)
            end)
            if not ok then os.setComputerLabel('E ' .. tostring(problem)) end
            """;

    /** The sides where CC sees a drive with a disk, and the sides where trunkline.sim reads the card, in turn. */
    private static final String SIDES = """
            local sim = require('trunkline.sim')
            while true do
              local cc, mine = {}, {}
              for _, side in ipairs(redstone.getSides()) do
                if peripheral.getType(side) == 'drive' and disk.isPresent(side) then cc[#cc + 1] = side end
                if sim.read(side) then mine[#mine + 1] = side end
              end
              os.setComputerLabel('cc=' .. table.concat(cc, ',') .. ' sim=' .. table.concat(mine, ','))
              sleep(0.1)
            end
            """;

    private static CellService cells() {
        return CellService.current();
    }

    private static boolean putByHand(ServerPlayer player, ItemStack card) {
        var phone = player.getInventory().getItem(0);
        player.getInventory().selected = 0;
        player.setItemInHand(InteractionHand.OFF_HAND, card);
        phone.use(player.level(), player, InteractionHand.MAIN_HAND);
        return phone.get(SimCardItem.SIM) != null;
    }

    /** As in the inventory: the card on the cursor, right-clicked on the phone in the first hotbar slot. */
    private static void rightClick(ServerPlayer player, ItemStack card) {
        var phone = player.getInventory().getItem(0);
        phone.getItem().overrideOtherStackedOnMe(phone, card, player.inventoryMenu.getSlot(36), ClickAction.SECONDARY,
                player, SlotAccess.NULL);
    }

    private static ItemStack carriedCard(ServerPlayer player) {
        var inventory = player.getInventory();
        for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
            if (inventory.getItem(slot).is(ModContent.SIM_CARD)) return inventory.removeItemNoUpdate(slot);
        }
        return ItemStack.EMPTY;
    }

    private static SimView page(ServerPlayer player, UUID phone) {
        return (SimView) cells().page(player, phone, "sim", false);
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 4 * LuaPacing.TIMEOUT_TICKS, batch = "sim_cards")
    public void aCardWrittenInADriveSetsUpAPhone(GameTestHelper helper) {
        var alice = Players.join(helper, "sim-alice", new BlockPos(1, 2, 4));
        var bob = Players.join(helper, "sim-bob", new BlockPos(2, 2, 4));
        Devices.place(helper, ROUTER, ModContent.ROUTER, alice);
        helper.setBlock(CABLE, ModContent.COPPER_CABLE);
        helper.setBlock(NIC, ModContent.NETWORK_INTERFACE);
        helper.setBlock(DRIVE, BuiltInRegistries.BLOCK.get(
                ResourceLocation.fromNamespaceAndPath("computercraft", "disk_drive")));
        var drive = (Container) helper.getLevel().getBlockEntity(helper.absolutePos(DRIVE));
        drive.setItem(0, new ItemStack(ModContent.SIM_CARD));
        drive.setChanged();
        TestComputers.boot(helper, COMPUTER, "computer_advanced", SERVER);

        var mine = new ItemStack(ModContent.CELLPHONE);
        var theirs = new ItemStack(ModContent.CELLPHONE);
        alice.getInventory().setItem(0, mine);
        bob.getInventory().setItem(0, theirs);
        var a = new UUID[1];
        var b = new UUID[1];
        var card = new ItemStack[2];

        helper.startSequence()
                .thenWaitUntil(LuaPacing.paced(() -> {
                    var label = TestComputers.label(helper, COMPUTER);
                    helper.assertTrue(label.equals("first 205"), "server: " + label);
                    helper.assertTrue(CellphoneItem.id(mine) != null && CellphoneItem.id(theirs) != null, "no ids");
                }))
                .thenExecute(() -> {
                    a[0] = CellphoneItem.id(mine);
                    b[0] = CellphoneItem.id(theirs);
                    card[0] = drive.removeItem(0, 1);
                    var shown = card[0].get(SimCardItem.LABEL);
                    helper.assertTrue(shown != null && shown.number().equals("205") && shown.name().equals("Alice"),
                            "label " + shown);
                    var copy = card[0].copy();
                    // No access point yet: everything is set up, and the rest waits for a signal.
                    rightClick(alice, card[0]);
                    helper.assertTrue(card[0].isEmpty() && mine.get(SimCardItem.SIM) != null, "not put in");
                    helper.assertTrue(!putByHand(bob, copy) && !copy.isEmpty(), "a copied card worked");
                })
                .thenIdle(5)
                .thenExecute(() -> {
                    var view = page(alice, a[0]);
                    helper.assertTrue(view.hello() && view.waiting() && view.name().equals("Alice")
                            && view.number().equals("205"), "page " + view);
                    helper.assertTrue(cells().contacts(alice, a[0]).size() == 1, "contacts");
                    helper.assertTrue(cells().data(alice, a[0]).home().equals("https://town.craft/"), "home page");
                    helper.assertTrue(cells().knownNetworks(alice, a[0]).size() == 1, "network not saved");
                    Devices.place(helper, AP, ModContent.ACCESS_POINT, alice);
                    Network.service(helper).changeSettings(Network.pos(helper, AP),
                            Map.of("ssid", SSID, "key", KEY, "range", "20"));
                })
                .thenWaitUntil(LuaPacing.paced(() -> {
                    helper.assertTrue(cells().state(alice, a[0]).registered(), "state " + cells().state(alice, a[0]));
                    helper.assertTrue(!page(alice, a[0]).waiting(), "still waiting");
                }))
                .thenExecute(() -> {
                    cells().sim(alice, a[0], new SimAction.Done());
                    helper.assertTrue(!page(alice, a[0]).hello(), "the page stayed");
                    drive.setItem(0, new ItemStack(ModContent.SIM_CARD));
                    drive.setChanged();
                })
                .thenWaitUntil(LuaPacing.paced(() -> {
                    var label = TestComputers.label(helper, COMPUTER);
                    helper.assertTrue(label.startsWith("second "), "server: " + label);
                }))
                // A card without a name; the password typed for the first one is used again.
                .thenExecute(() -> {
                    card[1] = drive.removeItem(0, 1);
                    helper.assertTrue(putByHand(bob, card[1]), "not put in by hand");
                })
                .thenWaitUntil(LuaPacing.paced(() -> helper.assertTrue(cells().state(bob, b[0]).registered(),
                        "state " + cells().state(bob, b[0]))))
                .thenExecute(() -> {
                    var view = page(bob, b[0]);
                    helper.assertTrue(view.hello() && view.name().isEmpty() && !view.number().equals("205"),
                            "page " + view);
                    cells().dial(bob, b[0], "205");
                })
                .thenWaitUntil(LuaPacing.paced(() -> helper.assertTrue(cells().calls(alice, a[0]).stream()
                        .anyMatch(c -> c.state() == PhoneState.RINGING_IN), "the number does not ring")))
                .thenExecute(() -> cells().hangup(bob, b[0]))
                .thenIdle(40)
                // Out of one phone and into another.
                .thenExecute(() -> {
                    cells().sim(bob, b[0], new SimAction.Eject());
                    bob.getInventory().clearContent();
                    bob.getInventory().setItem(0, theirs);
                    cells().sim(alice, a[0], new SimAction.Eject());
                    var moved = carriedCard(alice);
                    helper.assertTrue(!moved.isEmpty(), "no card came out");
                    helper.assertTrue(cells().contacts(alice, a[0]).size() == 1, "what was added has to stay");
                    rightClick(bob, moved);
                })
                .thenWaitUntil(LuaPacing.paced(() -> {
                    helper.assertTrue("205".equals(cells().state(bob, b[0]).number()), "number did not move");
                    helper.assertTrue(cells().contacts(bob, b[0]).size() == 1
                            && cells().data(bob, b[0]).home().equals("https://town.craft/"), "not set up again");
                    helper.assertTrue(cells().state(bob, b[0]).registered(), "state " + cells().state(bob, b[0]));
                    helper.assertTrue(!"205".equals(cells().state(alice, a[0]).number()), "two phones");
                }))
                .thenExecute(() -> {
                    alice.getInventory().clearContent();
                    bob.getInventory().clearContent();
                    alice.leave();
                    bob.leave();
                    Network.clear(helper, AP, ROUTER, CABLE, NIC, COMPUTER, DRIVE);
                })
                .thenSucceed();
    }

    private static final BlockPos REGISTRY = new BlockPos(4, 2, 3);
    private static final BlockPos TOWER = new BlockPos(4, 2, 1);
    private static final String CARRIER = "lease-gt.craft";

    /** An exchange of its own domain with a certificate, so that it signs carrier passes. */
    private static final String CARRIER_EXCHANGE = """
            local ok, problem = pcall(function()
              repeat
                local nic = trunkline.interfaces().eth0
                sleep(0.2)
              until nic and nic.address
              if not fs.exists('/pkg/exchange') then fs.copy('/rom/trunkline-test/exchange', '/pkg/exchange') end
              local registry = require('trunkline.registry')
              local domain = 'lease-gt.craft'
              if not registry.loadKey(domain) then assert(registry.register(domain)) end
              local record = assert(require('trunkline.dnsserver').record(
                { name = '@', type = 'A', value = trunkline.interfaces().eth0.address:match('^[^/]+') }, domain))
              assert(registry.setRecords(domain, { record }))
              assert(shell.run('/pkg/exchange/pbxd.lua', 'init', domain, '--signup', 'on', '--cert', 'on'))
              os.setComputerLabel('ready')
              shell.run('/pkg/exchange/pbxd.lua')
            end)
            if not ok then os.setComputerLabel('E ' .. tostring(problem)) end
            """;

    /** A tower leased to a carrier serves that carrier's subscriber, and stops when the lease is revoked. */
    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 4 * LuaPacing.TIMEOUT_TICKS, batch = "sim_lease")
    public void aLeasedTowerServesTheCarriersSubscriber(GameTestHelper helper) {
        var alice = Players.join(helper, "lease-alice", new BlockPos(1, 2, 4));
        Devices.place(helper, ROUTER, ModContent.ROUTER, alice);
        helper.setBlock(CABLE, ModContent.COPPER_CABLE);
        helper.setBlock(NIC, ModContent.NETWORK_INTERFACE);
        helper.setBlock(REGISTRY, ModContent.REGISTRY_NODE);
        Devices.place(helper, AP, ModContent.ACCESS_POINT, alice);
        Network.service(helper).changeSettings(Network.pos(helper, AP),
                Map.of("ssid", SSID, "key", KEY, "range", "20"));
        TestComputers.boot(helper, COMPUTER, "computer_advanced", CARRIER_EXCHANGE);
        var mine = new ItemStack(ModContent.CELLPHONE);
        alice.getInventory().setItem(0, mine);
        var a = new UUID[1];
        var lease = (java.util.function.Consumer<Boolean>) blocked -> {
            var engine = dev.trunkline.mod.net.NetworkService.current().engine();
            engine.locked(() -> {
                engine.baseAccess().setMode(Network.pos(helper, TOWER), dev.trunkline.core.engine.BaseAccess.Mode.CARRIERS);
                engine.baseAccess().change(Network.pos(helper, TOWER), CARRIER,
                        new dev.trunkline.core.engine.BaseAccess.Change(4000L, 100_000L, null, blocked, true, 0, 0),
                        dev.trunkline.core.service.CustomerBook.Options.NONE, System.currentTimeMillis());
                return null;
            });
        };
        var says = (java.util.function.Supplier<String>) () -> {
            var engine = dev.trunkline.mod.net.NetworkService.current().engine();
            var state = cells().state(alice, a[0]);
            var page = page(alice, a[0]);
            return "state " + state + "; sim " + page + "; subscribers " + engine.locked(
                    () -> engine.baseAccess().subscribers(Network.pos(helper, TOWER)))
                    + "; networks " + cells().networks(alice, a[0]);
        };
        var served = (java.util.function.BooleanSupplier) () -> {
            var state = cells().state(alice, a[0]);
            return state.registered() && "lease-tower".equals(state.network());
        };

        // A newcomer, to whom the mast says why it does not take the phone.
        var bob = Players.join(helper, "lease-bob", new BlockPos(2, 2, 4));
        var theirs = new ItemStack(ModContent.CELLPHONE);
        bob.getInventory().setItem(0, theirs);
        var why = (java.util.function.BiFunction<ServerPlayer, UUID, String>) (player, phone) -> cells()
                .networks(player, phone).stream().filter(n -> n.ssid().equals("lease-tower")).findFirst()
                .map(n -> cells().carrierRefusal(player, phone, n)).orElse("out of range");

        helper.startSequence()
                .thenWaitUntil(LuaPacing.paced(() -> {
                    var label = TestComputers.label(helper, COMPUTER);
                    helper.assertTrue(label.equals("ready"), "exchange: " + label);
                    helper.assertTrue(CellphoneItem.id(mine) != null, "no id");
                }))
                .thenIdle(40)
                .thenExecute(() -> {
                    a[0] = CellphoneItem.id(mine);
                    cells().join(alice, a[0], SSID, KEY);
                })
                .thenIdle(40)
                .thenExecute(() -> cells().signUp(alice, a[0], CARRIER, ""))
                .thenWaitUntil(LuaPacing.paced(() -> helper.assertTrue(cells().state(alice, a[0]).registered(),
                        "not signed up: " + cells().state(alice, a[0]))))
                .thenExecute(() -> {
                    helper.assertTrue(putByHand(alice, new ItemStack(ModContent.SIM_CARD)), "not put in");
                    cells().sim(alice, a[0], new SimAction.Move());
                })
                .thenWaitUntil(LuaPacing.paced(() -> helper.assertTrue(cells().state(alice, a[0]).registered(),
                        "not registered from the card: " + cells().state(alice, a[0]))))
                .thenExecute(() -> {
                    Devices.place(helper, TOWER, ModContent.RADIO_TOWER, alice);
                    Network.service(helper).changeSettings(Network.pos(helper, TOWER),
                            Map.of("channel", "lease-tower"));
                    lease.accept(false);
                })
                .thenIdle(40)
                .thenExecute(() -> helper.setBlock(AP, net.minecraft.world.level.block.Blocks.AIR))
                .thenWaitUntil(LuaPacing.paced(() -> helper.assertTrue(served.getAsBoolean(), says.get())))
                .thenExecute(() -> {
                    var id = CellphoneItem.id(theirs);
                    helper.assertTrue(why.apply(alice, a[0]).isEmpty(), "subscriber: " + why.apply(alice, a[0]));
                    helper.assertTrue(why.apply(bob, id).equals("no_sim"), "no card: " + why.apply(bob, id));
                    var card = new ItemStack(ModContent.SIM_CARD);
                    Sims.get(helper.getLevel().getServer()).write(card, new PhoneConfig("7002", null, "10.9.9.9",
                            "sim.7002", "secret".getBytes(StandardCharsets.UTF_8)),
                            new SimSetup("", List.of(), "", List.of()));
                    rightClick(bob, card);
                })
                .thenIdle(5)
                .thenExecute(() -> {
                    var id = CellphoneItem.id(theirs);
                    helper.assertTrue(why.apply(bob, id).equals("sim_new"), "new card: " + why.apply(bob, id));
                })
                .thenExecute(() -> lease.accept(true))
                .thenWaitUntil(LuaPacing.paced(() -> helper.assertTrue(!served.getAsBoolean(),
                        "served after the lease was revoked: " + says.get())))
                .thenExecute(() -> helper.assertTrue(why.apply(alice, a[0]).equals("not_served"),
                        "revoked: " + why.apply(alice, a[0])))
                .thenExecute(() -> lease.accept(false))
                .thenWaitUntil(LuaPacing.paced(() -> helper.assertTrue(served.getAsBoolean(),
                        "not served after the restore: " + says.get())))
                .thenExecute(() -> {
                    bob.getInventory().clearContent();
                    bob.leave();
                    alice.getInventory().clearContent();
                    alice.leave();
                    Network.clear(helper, TOWER, ROUTER, CABLE, NIC, COMPUTER, REGISTRY);
                })
                .thenSucceed();
    }

    /** Computers (below) and turtles (above), one of each facing every way, a drive moved round all of them. */
    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 4 * LuaPacing.TIMEOUT_TICKS, batch = "sim_cards")
    public void aDriveIsFoundOnTheSideWhichCcNamesSo(GameTestHelper helper) {
        var positions = new ArrayList<BlockPos>();
        var facings = new ArrayList<Direction>();
        for (var block : List.of("computer_normal", "turtle_normal")) {
            int y = block.startsWith("computer") ? 2 : 5;
            for (var facing : Direction.Plane.HORIZONTAL) {
                int i = facing.get2DDataValue();
                var pos = new BlockPos(1 + 4 * (i % 2), y, 1 + 4 * (i / 2));
                TestComputers.boot(helper, pos, block, SIDES);
                helper.setBlock(pos, helper.getBlockState(pos)
                        .setValue(BlockStateProperties.HORIZONTAL_FACING, facing));
                positions.add(pos);
                facings.add(facing);
            }
        }
        var drive = BuiltInRegistries.BLOCK.get(ResourceLocation.fromNamespaceAndPath("computercraft", "disk_drive"));
        var sequence = helper.startSequence();
        for (var direction : Direction.values()) {
            sequence.thenWaitUntil(LuaPacing.paced(() -> {
                for (var pos : positions) {
                    var label = TestComputers.label(helper, pos);
                    helper.assertTrue(label.equals("cc= sim="), "before " + direction + " at " + pos + ": " + label);
                }
            })).thenExecute(() -> {
                for (var pos : positions) {
                    var at = pos.relative(direction);
                    helper.setBlock(at, drive);
                    var container = (Container) helper.getLevel().getBlockEntity(helper.absolutePos(at));
                    container.setItem(0, new ItemStack(ModContent.SIM_CARD));
                    container.setChanged();
                }
            }).thenWaitUntil(LuaPacing.paced(() -> {
                var wrong = new ArrayList<String>();
                for (int i = 0; i < positions.size(); i++) {
                    var label = TestComputers.label(helper, positions.get(i));
                    var sides = label.split("[= ]", -1);
                    if (sides.length != 4 || sides[1].isEmpty() || !sides[1].equals(sides[3])) {
                        wrong.add((positions.get(i).getY() == 2 ? "computer " : "turtle ") + facings.get(i)
                                + " [" + label + "]");
                    }
                }
                helper.assertTrue(wrong.isEmpty(), "drive to the " + direction + ": " + wrong);
            })).thenExecute(() -> {
                for (var pos : positions) {
                    var at = pos.relative(direction);
                    ((Container) helper.getLevel().getBlockEntity(helper.absolutePos(at))).clearContent();
                    helper.setBlock(at, Blocks.AIR);
                }
            });
        }
        sequence.thenExecute(() -> Network.clear(helper, positions.toArray(BlockPos[]::new))).thenSucceed();
    }

    /** A drive on either flank: what the card API reads on a side is what CC calls that side. */
    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = LuaPacing.TIMEOUT_TICKS, batch = "sim_cards")
    public void aDriveOnEitherFlankIsReadUnderCcsName(GameTestHelper helper) {
        var sims = Sims.get(helper.getLevel().getServer());
        var computer = new BlockPos(3, 2, 6);
        var flanks = List.of(computer.east(), computer.west());
        for (int i = 0; i < flanks.size(); i++) {
            helper.setBlock(flanks.get(i), BuiltInRegistries.BLOCK.get(
                    ResourceLocation.fromNamespaceAndPath("computercraft", "disk_drive")));
            var drive = (Container) helper.getLevel().getBlockEntity(helper.absolutePos(flanks.get(i)));
            var card = new ItemStack(ModContent.SIM_CARD);
            sims.write(card, new PhoneConfig("710" + i, null, "10.9.9.9", "sim.710" + i,
                    "secret".getBytes(StandardCharsets.UTF_8)),
                    new SimSetup("", List.of(), "", List.of()));
            drive.setItem(0, card);
            drive.setChanged();
        }
        TestComputers.boot(helper, computer, "computer_advanced", """
                local ok, problem = pcall(function()
                  sleep(1)
                  local sim = require('trunkline.sim')
                  for _, side in ipairs({ 'left', 'right' }) do
                    local shown = assert(sim.read(side))
                    assert(shown.number == disk.getLabel(side), side .. ' reads ' .. shown.number)
                  end
                  assert(sim.findDrive())
                end)
                os.setComputerLabel(ok and 'flanks ok' or 'E ' .. tostring(problem))
                """);
        LuaPacing.succeedWhen(helper, () -> {
            var label = TestComputers.label(helper, computer);
            helper.assertTrue(label.equals("flanks ok"), "computer: " + label);
        });
    }

    @GameTest(template = EMPTY_STRUCTURE, batch = "sim_cards")
    public void aBlankCardSaysSoAndTheNumberGoesWithACard(GameTestHelper helper) {
        var sims = Sims.get(helper.getLevel().getServer());
        var carol = Players.join(helper, "sim-carol", new BlockPos(1, 2, 1));
        var dave = Players.join(helper, "sim-dave", new BlockPos(3, 2, 1));
        var mine = new ItemStack(ModContent.CELLPHONE);
        var theirs = new ItemStack(ModContent.CELLPHONE);
        carol.getInventory().setItem(0, mine);
        dave.getInventory().setItem(0, theirs);
        var card = new ItemStack(ModContent.SIM_CARD);
        sims.write(card, new PhoneConfig("7001", null, "10.9.9.9", "sim.7001",
                "secret".getBytes(StandardCharsets.UTF_8)),
                new SimSetup("", List.of(), "", List.of()));

        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(CellphoneItem.id(mine) != null
                        && CellphoneItem.id(theirs) != null, "no ids"))
                .thenExecute(() -> {
                    rightClick(dave, new ItemStack(ModContent.SIM_CARD));
                    helper.assertTrue(page(dave, CellphoneItem.id(theirs)).state().equals("blank"), "blank");
                    cells().sim(dave, CellphoneItem.id(theirs), new SimAction.Eject());
                    helper.assertTrue(carriedCard(dave).get(SimCardItem.LABEL) == null, "a blank card has a label");
                    rightClick(carol, card);
                })
                .thenIdle(5)
                .thenExecute(() -> {
                    var id = CellphoneItem.id(mine);
                    cells().sim(carol, id, new SimAction.Eject());
                    rightClick(dave, carriedCard(carol));
                })
                .thenIdle(5)
                .thenExecute(() -> {
                    helper.assertTrue(cells().state(dave, CellphoneItem.id(theirs)).number().equals("7001"), "number");
                    carol.getInventory().clearContent();
                    dave.getInventory().clearContent();
                    carol.leave();
                    dave.leave();
                })
                .thenSucceed();
    }
}
