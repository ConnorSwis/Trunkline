package dev.trunkline.gametest;

import static dev.trunkline.gametest.GameTests.EMPTY_STRUCTURE;

import com.google.gson.GsonBuilder;
import dan200.computercraft.api.ComputerCraftAPI;
import dev.trunkline.core.phone.PhoneConfig;
import dev.trunkline.core.phone.PhoneState;
import dev.trunkline.core.security.ComputerRights;
import dev.trunkline.mod.relay.NetworkRelayBlockEntity;
import dev.trunkline.mod.DeviceGrants;
import dev.trunkline.mod.ModContent;
import dev.trunkline.mod.gui.Unlocks;
import dev.trunkline.mod.block.DeviceSettings;
import dev.trunkline.mod.fax.FaxBlockEntity;
import dev.trunkline.mod.gui.phone.PhoneAction;
import dev.trunkline.mod.locker.LockerAction;
import dev.trunkline.mod.locker.LockerBlockEntity;
import dev.trunkline.mod.locker.LockerScreens;
import dev.trunkline.core.json.Json;
import dev.trunkline.core.registry.RootRegistry;
import dev.trunkline.core.security.Crypto;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.server.network.Filterable;
import net.minecraft.world.item.component.WrittenBookContent;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.Container;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;

/**
 * Every peripheral placed and called from real computers; the tables returned and the events queued are compared
 * with the API reference (docs/api, {@link ApiShapes}). The programs are in resources/trunkline-apishapes.
 */
public final class ApiShapesGameTests {
    private static final BlockPos MAIN = new BlockPos(3, 2, 3);
    private static final BlockPos ROUTER = new BlockPos(4, 2, 3);
    private static final BlockPos SWITCH = new BlockPos(3, 2, 2);
    private static final BlockPos REGISTRY = new BlockPos(3, 2, 4);
    private static final BlockPos LOCKER = new BlockPos(2, 2, 3);
    private static final BlockPos CHEST = new BlockPos(3, 1, 3);
    private static final BlockPos FAX = new BlockPos(3, 3, 3);
    private static final BlockPos FAX_CABLE = new BlockPos(4, 3, 3);
    private static final BlockPos CUT = new BlockPos(5, 2, 3);
    private static final BlockPos NIC_A = new BlockPos(6, 2, 3);
    private static final BlockPos A = new BlockPos(7, 2, 3);
    private static final BlockPos B_CABLE = new BlockPos(4, 2, 4);
    private static final BlockPos NIC_B = new BlockPos(4, 2, 5);
    private static final BlockPos B = new BlockPos(4, 2, 6);
    private static final BlockPos FAR_ROUTER = new BlockPos(4, 2, 2);
    private static final BlockPos FAR = new BlockPos(5, 2, 2);
    private static final BlockPos PHONE = new BlockPos(4, 1, 2);
    private static final BlockPos PHONE_COMPUTER = new BlockPos(5, 1, 2);
    private static final BlockPos OTHER_PHONE = new BlockPos(4, 2, 1);
    private static final BlockPos OTHER_FAX = new BlockPos(4, 1, 4);
    private static final BlockPos SENDER = new BlockPos(5, 1, 4);
    private static final BlockPos BASE = new BlockPos(1, 5, 6);
    private static final BlockPos BASE_ROUTER = new BlockPos(2, 5, 6);
    private static final BlockPos RADIO = new BlockPos(1, 5, 5);
    private static final BlockPos TURTLE = new BlockPos(1, 5, 3);
    private static final BlockPos TOWER = new BlockPos(6, 6, 1);
    private static final BlockPos MAST = new BlockPos(6, 6, 2);
    private static final BlockPos RACK = new BlockPos(5, 6, 2);
    private static final BlockPos BACKBONE = new BlockPos(7, 6, 2);
    private static final BlockPos OTHER_BACKBONE = new BlockPos(7, 6, 6);
    private static final BlockPos DRIVE = new BlockPos(6, 7, 2);

    private static final BlockPos EXTRA = new BlockPos(1, 3, 1);
    private static final BlockPos TAP = new BlockPos(0, 3, 1);
    private static final BlockPos RELAY = new BlockPos(2, 3, 1);

    // A small network of its own for the relay, the tap, and approval at a router and a switch.
    private static final BlockPos GATE_NIC = new BlockPos(1, 10, 3);
    private static final BlockPos GATE = new BlockPos(2, 10, 3);
    private static final BlockPos GATE_RELAY = new BlockPos(2, 10, 2);
    private static final BlockPos GATE_TAP = new BlockPos(3, 10, 3);
    private static final BlockPos GATE_ROUTER = new BlockPos(5, 10, 2);
    private static final BlockPos MANAGER = new BlockPos(6, 10, 2);
    private static final BlockPos GATE_SWITCH = new BlockPos(7, 10, 2);
    private static final BlockPos NEWCOMER = new BlockPos(7, 10, 4);
    private static final List<BlockPos> GATE_CABLES = List.of(new BlockPos(1, 10, 1), new BlockPos(2, 10, 1),
            new BlockPos(3, 10, 1), new BlockPos(4, 10, 1), new BlockPos(5, 10, 1), new BlockPos(6, 10, 1),
            new BlockPos(7, 10, 1), new BlockPos(1, 10, 2), new BlockPos(3, 10, 2), new BlockPos(7, 10, 3));
    private static final int NEWCOMER_ID = 9601;
    // A provider with its access router, and the terminal and home router of a customer.
    private static final BlockPos ISP = new BlockPos(2, 13, 3);
    private static final BlockPos ISP_NIC = new BlockPos(1, 13, 3);
    private static final BlockPos ACCESS_ROUTER = new BlockPos(2, 13, 4);
    private static final BlockPos ISP_REGISTRY = new BlockPos(0, 13, 4);
    private static final BlockPos HOME_ROUTER = new BlockPos(3, 13, 3);
    private static final BlockPos PEER_ROUTER = new BlockPos(2, 15, 4);
    private static final List<BlockPos> ISP_CABLES = List.of(new BlockPos(1, 13, 4), new BlockPos(3, 13, 4),
            new BlockPos(3, 13, 2), new BlockPos(2, 14, 4));

    /** Two more towers for what {@code getSite} lists: one linked to the tower, one on another channel. */
    private static final BlockPos LINKED_TOWER = new BlockPos(1, 6, 1);
    private static final BlockPos NEARBY_TOWER = new BlockPos(3, 6, 1);

    private static final BlockPos LATE_ROUTER = new BlockPos(2, 12, 3);
    private static final BlockPos SECOND_ROUTER = new BlockPos(2, 12, 1);
    private static final BlockPos TAKEN_CABLE = new BlockPos(2, 12, 4);
    private static final BlockPos SHARED_CABLE = new BlockPos(2, 12, 2);
    private static final int TIMEOUT = 30_000;

    private static String lua(String name) {
        try (var in = ApiShapesGameTests.class.getResourceAsStream("/trunkline-apishapes/" + name + ".lua")) {
            if (in == null) throw new IllegalStateException("no program " + name);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** The computers, by the name of their program. */
    private static final class Computers {
        final GameTestHelper helper;
        final Map<String, BlockPos> positions = new LinkedHashMap<>();
        final Map<String, Integer> ids = new LinkedHashMap<>();

        Computers(GameTestHelper helper) {
            this.helper = helper;
        }

        int boot(String name, BlockPos pos, String block, CompoundTag tag) {
            positions.put(name, pos);
            var id = TestComputers.boot(helper, pos, block, lua("lib") + lua(name), tag);
            ids.put(name, id);
            return id;
        }

        int boot(String name, BlockPos pos) {
            return boot(name, pos, "computer_normal", new CompoundTag());
        }

        /** Asserts that the program says this; a program which failed says why. */
        void says(String name, String expected) {
            var label = TestComputers.label(helper, positions.get(name));
            helper.assertTrue(label.equals(expected), name + " says '" + label + "', not '" + expected + "'");
        }

        void at(String name, String stage) {
            says(name, "at " + stage);
        }

        /** Lets the program go on from a stage, with these values. */
        void go(String name, String stage, Map<String, String> values) {
            var text = new StringBuilder("{");
            values.forEach((key, value) -> text.append(key).append("=\"").append(value).append("\","));
            var disk = ComputerCraftAPI.createSaveDirMount(helper.getLevel().getServer(), "computer/" + ids.get(name),
                    1_000_000);
            try (var channel = disk.openFile("go_" + stage, java.util.Set.of(java.nio.file.StandardOpenOption.WRITE,
                    java.nio.file.StandardOpenOption.CREATE))) {
                channel.write(java.nio.ByteBuffer.wrap(text.append('}').toString().getBytes(StandardCharsets.UTF_8)));
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }

        void go(String name, String stage) {
            go(name, stage, Map.of());
        }
    }

    private static Block computercraft(String name) {
        return BuiltInRegistries.BLOCK.get(ResourceLocation.fromNamespaceAndPath("computercraft", name));
    }

    private static String id(GameTestHelper helper, BlockPos pos) {
        var id = Network.engine(helper).deviceId(Network.pos(helper, pos));
        helper.assertTrue(id != null, "no device at " + pos);
        return id.toString();
    }

    /** The address of the block's own network host, or null while it has none. */
    private static String address(GameTestHelper helper, BlockPos pos) {
        var host = Network.engine(helper).builtinHost(Network.pos(helper, pos));
        if (host == null) return null;
        return host.interfaces().stream().filter(i -> i.address() != null)
                .map(i -> i.address().address().toString()).findFirst().orElse(null);
    }

    private static String computerAddress(GameTestHelper helper, int computer) {
        return Network.engine(helper).host(computer).interfaces().stream().filter(i -> i.address() != null)
                .map(i -> i.address().address().toString()).findFirst().orElse(null);
    }

    private static FaxBlockEntity fax(GameTestHelper helper, BlockPos pos) {
        return (FaxBlockEntity) helper.getLevel().getBlockEntity(helper.absolutePos(pos));
    }

    private static LockerBlockEntity locker(GameTestHelper helper) {
        return (LockerBlockEntity) helper.getLevel().getBlockEntity(helper.absolutePos(LOCKER));
    }

    private static NetworkRelayBlockEntity relay(GameTestHelper helper) {
        return (NetworkRelayBlockEntity) helper.getLevel().getBlockEntity(helper.absolutePos(GATE_RELAY));
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = TIMEOUT, batch = "api_shapes")
    public void whatPeripheralsReturnAndQueueIsWhatTheReferenceSays(GameTestHelper helper) {
        var alice = Players.join(helper, "shape-alice", new BlockPos(1, 2, 1));
        alice.setGameMode(GameType.SURVIVAL);
        var bob = Players.join(helper, "shape-bob", new BlockPos(2, 2, 1));
        bob.setGameMode(GameType.SURVIVAL);
        var service = Network.service(helper);
        var engine = service.engine();

        var devices = new LinkedHashMap<BlockPos, Block>();
        devices.put(ROUTER, ModContent.ROUTER);
        devices.put(SWITCH, ModContent.NETWORK_SWITCH);
        devices.put(REGISTRY, ModContent.REGISTRY_NODE);
        devices.put(LOCKER, ModContent.LOCKER);
        devices.put(FAX, ModContent.FAX_MACHINE);
        devices.put(NIC_A, ModContent.NETWORK_INTERFACE);
        devices.put(NIC_B, ModContent.NETWORK_INTERFACE);
        devices.put(FAR_ROUTER, ModContent.ROUTER);
        devices.put(PHONE, ModContent.PHONE);
        devices.put(OTHER_PHONE, ModContent.PHONE);
        devices.put(OTHER_FAX, ModContent.FAX_MACHINE);
        devices.put(BASE, ModContent.ACCESS_POINT);
        devices.put(BASE_ROUTER, ModContent.ROUTER);
        devices.put(TOWER, ModContent.RADIO_TOWER);
        devices.put(RACK, ModContent.SERVER_RACK);
        devices.put(BACKBONE, ModContent.BACKBONE_TERMINAL);
        devices.put(OTHER_BACKBONE, ModContent.BACKBONE_TERMINAL);
        devices.put(TAP, ModContent.CABLE_TAP);
        devices.put(RELAY, ModContent.NETWORK_RELAY);
        devices.put(GATE_NIC, ModContent.NETWORK_INTERFACE);
        devices.put(GATE_RELAY, ModContent.NETWORK_RELAY);
        devices.put(GATE_TAP, ModContent.CABLE_TAP);
        devices.put(GATE_ROUTER, ModContent.ROUTER);
        devices.put(GATE_SWITCH, ModContent.NETWORK_SWITCH);
        devices.put(ISP_NIC, ModContent.NETWORK_INTERFACE);
        devices.put(ACCESS_ROUTER, ModContent.ROUTER);
        devices.put(ISP_REGISTRY, ModContent.REGISTRY_NODE);
        devices.put(PEER_ROUTER, ModContent.ROUTER);
        for (var cable : List.of(FAX_CABLE, CUT, B_CABLE)) helper.setBlock(cable, ModContent.COPPER_CABLE);
        for (var cable : GATE_CABLES) helper.setBlock(cable, ModContent.COPPER_CABLE);
        for (var cable : ISP_CABLES) helper.setBlock(cable, ModContent.COPPER_CABLE);
        devices.forEach((pos, block) -> Devices.place(helper, pos, block, alice));
        // The reference's router calls are those of a plain router; a home router refuses static routes.
        for (var pos : List.of(ROUTER, FAR_ROUTER, BASE_ROUTER, GATE_ROUTER, PEER_ROUTER)) Devices.plainRouter(helper, pos);
        for (var pos : devices.keySet()) {
            if (!pos.equals(RACK)) {
                engine.setDevicePassword(Network.pos(helper, pos), "pw".getBytes(StandardCharsets.UTF_8));
            }
        }
        // A password locks a block's screen for its owner too; alice has typed the locker's, as after setting it.
        Unlocks.setBy(service, alice, Network.pos(helper, LOCKER));
        service.changeSettings(Network.pos(helper, BASE), Map.of("ssid", "shape-ap", "key", "open sesame"));
        Devices.place(helper, LINKED_TOWER, ModContent.RADIO_TOWER, alice);
        Devices.place(helper, NEARBY_TOWER, ModContent.RADIO_TOWER, alice);
        service.changeSettings(Network.pos(helper, LINKED_TOWER), Map.of("channel", "Ridge", "key", "open sesame"));
        service.changeSettings(Network.pos(helper, NEARBY_TOWER), Map.of("channel", "Hill"));
        service.changeSettings(Network.pos(helper, BACKBONE),
                Map.of(DeviceSettings.PAIR, Network.pos(helper, OTHER_BACKBONE).toString()));
        service.changeSettings(Network.pos(helper, OTHER_BACKBONE),
                Map.of(DeviceSettings.PAIR, Network.pos(helper, BACKBONE).toString()));
        var phones = engine.phones();
        phones.configure(phones.hostId(Network.pos(helper, OTHER_PHONE)),
                new PhoneConfig("206", null, null, null, null));

        helper.setBlock(CHEST, Blocks.CHEST);
        ((Container) helper.getLevel().getBlockEntity(helper.absolutePos(CHEST))).setItem(0,
                new ItemStack(Items.APPLE, 16));
        helper.assertTrue(LockerScreens.perform(alice, locker(helper), new LockerAction.Attached(true)).isEmpty(),
                "attached control");
        // For what a computer takes out of the locker, the fax's slot and the registry's list of names.
        helper.setBlock(LOCKER.below(), Blocks.CHEST);
        fax(helper, FAX).setItem(FaxBlockEntity.DOCUMENT, letter());
        register(helper, alice.getUUID().toString());
        helper.setBlock(EXTRA.above(), ModContent.SIGNAL_LAMP);
        helper.setBlock(DRIVE, computercraft("disk_drive"));
        var drive = (Container) helper.getLevel().getBlockEntity(helper.absolutePos(DRIVE));
        drive.setItem(0, new ItemStack(ModContent.SIM_CARD));
        drive.setChanged();

        var computers = new Computers(helper);
        computers.boot("main", MAIN);
        computers.boot("far", FAR);
        computers.boot("peer", B);
        computers.boot("card", A);
        computers.boot("sender", SENDER);
        computers.boot("phone", PHONE_COMPUTER);
        computers.boot("radio", RADIO);
        computers.boot("mast", MAST);
        computers.boot("extra", EXTRA);
        computers.boot("gate", GATE);
        computers.boot("mgr", MANAGER);
        computers.boot("isp", ISP);
        var upgrade = new CompoundTag();
        upgrade.putString("id", "trunkline:wireless_nic");
        var tag = new CompoundTag();
        tag.put("RightUpgrade", upgrade);
        computers.boot("turtle", TURTLE, "turtle_normal", tag);
        fax(helper, FAX).grants().set(computers.ids.get("main"), DeviceGrants.SEND | DeviceGrants.RECEIVE | DeviceGrants.READ | DeviceGrants.ADMIN);
        fax(helper, OTHER_FAX).grants().set(computers.ids.get("sender"), DeviceGrants.SEND | DeviceGrants.RECEIVE | DeviceGrants.READ | DeviceGrants.ADMIN);

        var values = new LinkedHashMap<String, String>();
        var base = Network.pos(helper, BASE);

        // A program which failed ends the test at once, with what it said.
        helper.onEachTick(() -> computers.positions.forEach((name, pos) -> {
            if (helper.getBlockState(pos).isAir()) return;
            if (TestComputers.label(helper, pos).equals("failed")) {
                helper.fail(name + " failed: " + TestComputers.read(helper, computers.ids.get(name), "error.txt"));
            }
        }));

        helper.startSequence()
                // Addresses first: everything which follows talks over them.
                .thenWaitUntil(LuaPacing.paced(() -> {
                    computers.at("card", "net");
                    computers.at("peer", "end");
                    computers.at("phone", "dial");
                    computers.at("main", "router");
                    computers.at("far", "accept");
                    computers.at("sender", "send");
                    computers.at("gate", "control");
                    computers.at("mgr", "approval");
                    computers.at("isp", "provider");
                    var a = computerAddress(helper, computers.ids.get("card"));
                    var b = computerAddress(helper, computers.ids.get("peer"));
                    var p2 = address(helper, OTHER_PHONE);
                    var to = address(helper, FAX);
                    helper.assertTrue(a != null && b != null && p2 != null && to != null
                            && address(helper, PHONE) != null && address(helper, OTHER_FAX) != null,
                            "no address yet: a=" + a + " b=" + b + " phone=" + p2 + " fax=" + to);
                    values.put("aaddr", a);
                    values.put("b", b);
                    values.put("p2", p2);
                    values.put("to", to);
                }))
                // The relay is switched: by the computer beside it once its owner allows, and over the network.
                .thenExecute(() -> {
                    var relay = relay(helper);
                    relay.newKey();
                    relay.setAttached(true);
                    computers.go("gate", "control");
                })
                .thenWaitUntil(LuaPacing.paced(() -> {
                    computers.at("gate", "redstone");
                    helper.assertTrue(!relay(helper).address().isEmpty(), "the relay has no address");
                }))
                .thenExecute(() -> {
                    values.put("relay", relay(helper).address());
                    values.put("key", relay(helper).key());
                    computers.go("gate", "redstone", values);
                })
                .thenExecuteAfter(5, () -> helper.setBlock(GATE_RELAY.above(), Blocks.REDSTONE_BLOCK))
                .thenWaitUntil(LuaPacing.paced(() -> computers.at("gate", "end")))
                .thenExecute(() -> computers.go("gate", "end"))
                // Approval: a device which comes afterwards waits at the switch, then at the router.
                .thenExecute(() -> computers.go("mgr", "approval"))
                .thenWaitUntil(LuaPacing.paced(() -> computers.at("mgr", "waiting")))
                .thenExecute(() -> {
                    helper.setBlock(NEWCOMER, ModContent.NETWORK_INTERFACE);
                    engine.attachNic(NEWCOMER_ID, "eth0", Network.pos(helper, NEWCOMER));
                    computers.go("mgr", "waiting");
                })
                .thenWaitUntil(LuaPacing.paced(() -> computers.at("mgr", "end")))
                .thenExecute(() -> computers.go("mgr", "end"))
                // The provider: its owner grants the rights on the router's screen, then a customer's line comes up.
                .thenExecute(() -> computers.go("isp", "provider"))
                .thenWaitUntil(LuaPacing.paced(() -> computers.at("isp", "rights")))
                .thenExecute(() -> {
                    var access = engine.deviceId(Network.pos(helper, ACCESS_ROUTER));
                    engine.locked(() -> {
                        engine.rights().set(access, computers.ids.get("isp"),
                                ComputerRights.ALL);
                        return null;
                    });
                    computers.go("isp", "rights");
                })
                .thenWaitUntil(LuaPacing.paced(() -> computers.at("isp", "line")))
                .thenExecute(() -> {
                    Devices.place(helper, HOME_ROUTER, ModContent.ROUTER, alice);
                    // Bob's access router, late on a cable of alice's, and a second router of his beside it.
                    helper.setBlock(TAKEN_CABLE, ModContent.COPPER_CABLE);
                    helper.setBlock(SHARED_CABLE, ModContent.COPPER_CABLE);
                    for (var pos : List.of(LATE_ROUTER, SECOND_ROUTER)) {
                        Devices.place(helper, pos, ModContent.ROUTER, bob);
                        engine.setDevicePassword(Network.pos(helper, pos), "pw".getBytes(StandardCharsets.UTF_8));
                        engine.router(Network.pos(helper, pos)).setName("late");
                    }
                    service.changeSettings(Network.pos(helper, LATE_ROUTER), Map.of(DeviceSettings.ROLE, "access"));
                    Devices.plainRouter(helper, SECOND_ROUTER);
                    engine.setDevicePassword(Network.pos(helper, HOME_ROUTER), "pw".getBytes(StandardCharsets.UTF_8));
                    computers.go("isp", "line");
                })
                .thenWaitUntil(LuaPacing.paced(() -> computers.at("isp", "managed")))
                .thenExecute(() -> {
                    var home = engine.deviceId(Network.pos(helper, HOME_ROUTER));
                    engine.locked(() -> {
                        engine.rights().set(home, computers.ids.get("isp"), java.util.Set.of(ComputerRights.SETTINGS));
                        return null;
                    });
                    computers.go("isp", "managed");
                })
                .thenWaitUntil(LuaPacing.paced(() -> computers.at("isp", "border")))
                .thenExecute(() -> computers.go("isp", "border", Map.of("peer", id(helper, PEER_ROUTER))))
                .thenWaitUntil(LuaPacing.paced(() -> computers.at("isp", "end")))
                .thenExecute(() -> computers.go("isp", "end"))
                .thenExecute(() -> computers.go("card", "net", values))
                // A has said everything it has to say while the cable is whole.
                .thenWaitUntil(LuaPacing.paced(() -> computers.says("card", "at cut")))
                .thenExecute(() -> {
                    values.put("a", id(helper, NIC_A));
                    values.put("b", id(helper, NIC_B));
                    values.put("r", id(helper, ROUTER));
                    values.put("r2", id(helper, FAR_ROUTER));
                    computers.go("main", "router", values);
                })
                .thenWaitUntil(LuaPacing.paced(() -> computers.at("main", "transit")))
                .thenExecute(() -> computers.go("far", "accept", values))
                .thenWaitUntil(LuaPacing.paced(() -> computers.at("far", "end")))
                // The cable to A breaks and is mended: the computer and the router hear of it.
                .thenExecute(() -> helper.setBlock(CUT, Blocks.AIR))
                .thenWaitUntil(LuaPacing.paced(() -> computers.says("card", "at mend")))
                .thenExecute(() -> helper.setBlock(CUT, ModContent.COPPER_CABLE))
                .thenWaitUntil(LuaPacing.paced(() -> computers.at("card", "end")))
                .thenExecute(() -> {
                    computers.go("main", "transit");
                    computers.go("far", "end");
                    computers.go("peer", "end");
                    computers.go("card", "end");
                })
                // The locker: a visitor opens the loaded slot, takes what is in it and closes it.
                .thenWaitUntil(LuaPacing.paced(() -> computers.at("main", "fax")))
                .thenExecute(() -> {
                    helper.useBlock(LOCKER, bob);
                    var code = locker(helper).entry().book.code(0);
                    var refused = LockerScreens.perform(bob, locker(helper), new LockerAction.Code(code));
                    helper.assertTrue(refused == null, "not opened: " + refused);
                    bob.containerMenu.clicked(0, 0, ClickType.QUICK_MOVE, bob);
                    bob.closeContainer();
                    computers.go("sender", "send", values);
                })
                .thenWaitUntil(LuaPacing.paced(() -> computers.says("sender", "at end")))
                .thenExecute(() -> computers.go("main", "fax"))
                // No paper yet: printing waits and says why. Then paper and ink go in.
                .thenWaitUntil(LuaPacing.paced(() -> computers.at("main", "paper")))
                .thenExecuteAfter(40, () -> {
                    fax(helper, FAX).setItem(FaxBlockEntity.PAPER, new ItemStack(Items.PAPER, 4));
                    fax(helper, FAX).setItem(FaxBlockEntity.INK, new ItemStack(Items.BLACK_DYE, 4));
                    computers.go("main", "paper");
                    computers.go("sender", "end");
                })
                // The phone calls the other one, which its owner answers.
                .thenExecute(() -> computers.go("phone", "dial", values))
                .thenWaitUntil(LuaPacing.paced(() -> computers.at("phone", "answer")))
                .thenExecute(() -> {
                    var call = phones.calls(phones.hostId(Network.pos(helper, OTHER_PHONE))).stream()
                            .filter(c -> c.state() == PhoneState.RINGING_IN).findFirst().orElseThrow();
                    Devices.open(helper, alice, OTHER_PHONE);
                    var answered = Devices.act(helper, alice, OTHER_PHONE, new PhoneAction.Answer(call.callId()));
                    helper.assertTrue(answered.ok(), "not answered: " + answered);
                    computers.go("phone", "answer");
                })
                // The radio: the turtle joins by key, then as the subscriber of a carrier.
                .thenWaitUntil(LuaPacing.paced(() -> {
                    computers.says("turtle", "at carried");
                    computers.at("radio", "joined");
                }))
                .thenExecute(() -> computers.go("radio", "joined"))
                .thenWaitUntil(LuaPacing.paced(() -> computers.at("radio", "traffic")))
                .thenExecute(() -> engine.locked(() -> {
                    engine.baseAccess().setSubscriber(computers.ids.get("turtle"), "wlan0", UUID.randomUUID(),
                            "other.mc", "300", engine.wallClock() + 3_600_000);
                    return null;
                }))
                .thenWaitUntil(LuaPacing.paced(() -> helper.assertTrue(engine.locked(() ->
                        engine.baseAccess().subscribers(base).stream().anyMatch(s -> s.up() > 0 && s.down() > 0)),
                        "no traffic of the subscriber yet")))
                .thenExecute(() -> computers.go("radio", "traffic"))
                .thenWaitUntil(LuaPacing.paced(() -> {
                    computers.at("radio", "end");
                    computers.says("mast", "done");
                    computers.says("phone", "done");
                    computers.at("main", "end");
                }))
                .thenExecute(() -> {
                    computers.go("turtle", "end");
                    computers.go("radio", "end");
                    computers.go("main", "end");
                })
                .thenWaitUntil(LuaPacing.paced(
                        () -> computers.positions.keySet().forEach(name -> computers.says(name, "done"))))
                .thenExecute(() -> {
                    var shapes = new ApiShapes();
                    var all = new ArrayList<String>();
                    computers.ids.forEach((name, computer) -> {
                        var recording = TestComputers.read(helper, computer, "record.json");
                        all.add(recording);
                        shapes.add(recording);
                    });
                    var faults = shapes.faults();
                    keep(all, shapes, faults);
                    alice.leave();
                    bob.leave();
                    locker(helper).contents().clear();
                    ((Container) helper.getLevel().getBlockEntity(helper.absolutePos(LOCKER.below()))).clearContent();
                    engine.locked(() -> engine.registry().delete("shape-owned.craft"));
                    Network.clear(helper, LOCKER.below());
                    Network.clear(helper, devices.keySet().toArray(BlockPos[]::new));
                    Network.clear(helper, FAX_CABLE, CUT, B_CABLE, CHEST, DRIVE, EXTRA.above(), LINKED_TOWER,
                            NEARBY_TOWER);
                    engine.detachNic(NEWCOMER_ID, "eth0");
                    Network.clear(helper, NEWCOMER, HOME_ROUTER, GATE_RELAY.above());
                    Network.clear(helper, LATE_ROUTER, SECOND_ROUTER, TAKEN_CABLE, SHARED_CABLE);
                    Network.clear(helper, GATE_CABLES.toArray(BlockPos[]::new));
                    Network.clear(helper, ISP_CABLES.toArray(BlockPos[]::new));
                    Network.clear(helper, computers.positions.values().toArray(BlockPos[]::new));
                    helper.assertTrue(faults.isEmpty(), faults.size() + " differences from the API reference:\n"
                            + String.join("\n", faults));
                })
                .thenSucceed();
    }

    private static ItemStack letter() {
        var book = new ItemStack(Items.WRITTEN_BOOK);
        book.set(DataComponents.WRITTEN_BOOK_CONTENT, new WrittenBookContent(Filterable.passThrough("Letter"),
                "alice", 0, List.of(Filterable.passThrough(Component.literal("Dear Bob"))), true));
        return book;
    }

    /** A name of the given player's in the registry. */
    private static void register(GameTestHelper helper, String playerId) {
        var engine = Network.engine(helper);
        var keys = Crypto.ed25519KeyPair();
        var name = "shape-owned.craft";
        engine.locked(() -> {
            var registry = engine.registry();
            var session = new RootRegistry.Session();
            session.identify("test", playerId);
            var nonce = (String) registry.handle(session, Map.of("op", "nonce"), engine.now()).get("nonce");
            var body = Json.write(Map.of());
            var message = ("trunkline-registry-v1\nregister\n" + name + "\n" + nonce + "\n" + body)
                    .getBytes(StandardCharsets.UTF_8);
            var reply = registry.handle(session, Map.of("op", "register", "domain", name, "nonce", nonce,
                    "pub", Crypto.toHex(keys.publicKey()), "body", body,
                    "sig", Crypto.toHex(Crypto.ed25519Sign(keys.privateSeed(), message))), engine.now());
            helper.assertTrue(Boolean.TRUE.equals(reply.get("ok")), "register: " + reply);
            return null;
        });
    }

    /** The recording, beside the other files of the test server, for whoever writes the reference. */
    private static void keep(List<String> recordings, ApiShapes shapes, List<String> faults) {
        var gson = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
        var folder = Path.of("api-shapes");
        try {
            Files.createDirectories(folder);
            Files.writeString(folder.resolve("recordings.json"), "[" + String.join(",", recordings) + "]");
            Files.writeString(folder.resolve("examples.json"), gson.toJson(shapes.fullest()));
            Files.writeString(folder.resolve("faults.txt"), String.join("\n", faults) + "\n");
            Files.writeString(folder.resolve("unseen-optional.txt"),
                    String.join("\n", shapes.unseenOptional()) + "\n");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
