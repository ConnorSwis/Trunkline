package dev.trunkline.gametest;

import static dev.trunkline.gametest.GameTests.EMPTY_STRUCTURE;

import dan200.computercraft.api.peripheral.IComputerAccess;
import dev.trunkline.core.addr.Cidr;
import dev.trunkline.core.addr.Ip4;
import dev.trunkline.core.fax.FaxDocument;
import dev.trunkline.core.fax.ReceivedFax;
import dev.trunkline.core.graph.Face;
import dev.trunkline.core.host.HostStack;
import dev.trunkline.core.json.Json;
import dev.trunkline.core.phone.PhoneConfig;
import dev.trunkline.core.registry.RootRegistry;
import dev.trunkline.core.router.PortConfig;
import dev.trunkline.core.security.Crypto;
import dev.trunkline.mod.ModContent;
import dev.trunkline.mod.block.DeviceSettings;
import dev.trunkline.mod.block.Lights;
import dev.trunkline.mod.fax.FaxBlockEntity;
import dev.trunkline.mod.fax.FaxLibrary;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ChunkPos;

/** Each reason behind a blue or red light sets it, and clears again when put right. */
public final class ConditionGameTests {
    private static final int WAIT = 45;
    /** Longer than the grace time of a missing address, and a look after it. */
    private static final int LONG = 160;

    /** The device shows this reason, in the colour of {@code level}. */
    private static void shows(GameTestHelper helper, BlockPos pos, Lights level, String reason) {
        var condition = Network.service(helper).lights().condition(Network.pos(helper, pos));
        var found = helper.getBlockState(pos).getValue(Lights.PROPERTY);
        helper.assertTrue(condition != null && condition.sentence().key().equals("gui.trunkline.light." + reason)
                && condition.level() == level && found == level, "expected " + level + " " + reason + " at " + pos
                + ", got " + found + " " + condition);
    }

    private static void clear(GameTestHelper helper, BlockPos pos, String after) {
        var condition = Network.service(helper).lights().condition(Network.pos(helper, pos));
        var found = helper.getBlockState(pos).getValue(Lights.PROPERTY);
        helper.assertTrue(condition == null && found != Lights.SETUP && found != Lights.FAULT,
                after + " at " + pos + ": " + found + " " + condition);
    }

    /** A computer on the interface block which asks for an address, unless one is given. */
    private static HostStack host(GameTestHelper helper, int id, BlockPos nic, String address) {
        var engine = Network.engine(helper);
        engine.attachNic(id, "eth0", Network.pos(helper, nic));
        var host = engine.host(id);
        if (address != null) fixed(host, address);
        host.start();
        return host;
    }

    private static void fixed(HostStack host, String address) {
        host.configureStatic("eth0", new Cidr(Ip4.parse(address), 24), null, List.of());
    }

    private static PortConfig port(String address, boolean auto, boolean dhcp, boolean enabled) {
        return new PortConfig(address == null ? null : new Cidr(Ip4.parse(address), 24), auto, dhcp, null, null,
                List.of(), enabled);
    }

    /** What a player does in the port dialog: another manual range, then the first one again. */
    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 1000)
    public void computersFollowAPortsAddressAndBack(GameTestHelper helper) {
        var router = new BlockPos(1, 2, 4);
        helper.setBlock(router, ModContent.ROUTER);
        var sockets = new ArrayList<BlockPos>();
        for (int x = 2; x <= 7; x++) {
            helper.setBlock(new BlockPos(x, 2, 4), ModContent.COPPER_CABLE);
            for (int z : new int[] { 3, 5 }) {
                var nic = new BlockPos(x, 2, z);
                helper.setBlock(nic, ModContent.NETWORK_INTERFACE);
                sockets.add(nic);
            }
        }
        var hosts = new ArrayList<HostStack>();
        var node = Network.pos(helper, router);
        var sequence = helper.startSequence().thenExecuteAfter(WAIT, () -> {
            for (var socket : sockets) hosts.add(host(helper, 7300 + hosts.size(), socket, null));
        });
        for (var subnet : List.of("10.44.0", "10.45.0", "10.44.0")) {
            sequence = sequence.thenExecuteAfter(100, () -> Network.engine(helper).router(node)
                    .setPort(Face.EAST.ordinal(), port(subnet + ".1", false, true, true)))
                    // Five seconds later every computer has asked again.
                    .thenExecuteAfter(100, () -> {
                        var range = Cidr.parse(subnet + ".0/24");
                        var have = hosts.stream().map(h -> h.interfaces().getFirst().address()).toList();
                        helper.assertTrue(have.stream().allMatch(a -> a != null && range.contains(a.address())),
                                "after the change to " + subnet + " the computers have " + have);
                    });
        }
        sequence.thenSucceed();
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 1500)
    public void routerReasons(GameTestHelper helper) {
        var router = new BlockPos(2, 2, 2);
        var hub = router.east();
        var nic = hub.east();
        var computer = new HostStack[1];
        var other = hub.north();
        int east = Face.EAST.ordinal();
        helper.setBlock(router, ModContent.ROUTER);
        helper.setBlock(hub, ModContent.NETWORK_SWITCH);
        var node = Network.pos(helper, router);
        helper.startSequence()
                .thenExecuteAfter(WAIT, () -> {
                    clear(helper, router, "a fresh router");
                    Network.engine(helper).router(node).setPort(east, port(null, false, true, true));
                })
                .thenExecuteAfter(WAIT, () -> {
                    shows(helper, router, Lights.SETUP, "router_no_address");
                    Network.engine(helper).router(node).setPort(east, port("10.61.0.1", false, true, false));
                })
                .thenExecuteAfter(WAIT, () -> {
                    shows(helper, router, Lights.SETUP, "router_off");
                    Network.engine(helper).router(node).setPort(east, port("10.61.0.1", false, false, true));
                })
                .thenExecuteAfter(WAIT, () -> {
                    clear(helper, router, "port on again");
                    helper.setBlock(nic, ModContent.NETWORK_INTERFACE);
                    computer[0] = host(helper, 7101, nic, null);
                })
                .thenExecuteAfter(LONG, () -> {
                    shows(helper, router, Lights.FAULT, "router_no_dhcp");
                    Network.engine(helper).router(node).setPort(east, port("10.61.0.1", false, true, true));
                })
                .thenExecuteAfter(LONG, () -> {
                    clear(helper, router, "DHCP on");
                    helper.setBlock(other, ModContent.ROUTER);
                    // The same address as the first router, on the same network.
                    Network.engine(helper).router(Network.pos(helper, other)).setPort(Face.SOUTH.ordinal(),
                            port("10.61.0.1", false, false, true));
                })
                .thenExecuteAfter(WAIT, () -> {
                    var lights = Network.service(helper).lights();
                    shows(helper, lights.condition(node) != null ? router : other, Lights.FAULT, "router_conflict");
                    Network.engine(helper).router(Network.pos(helper, other)).setPort(Face.SOUTH.ordinal(),
                            port("10.61.1.1", false, false, true));
                })
                .thenExecuteAfter(WAIT, () -> {
                    clear(helper, router, "conflict gone");
                    clear(helper, other, "conflict gone");
                    Network.clear(helper, router, hub, nic, other);
                })
                .thenSucceed();
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 1000)
    public void interfaceReasons(GameTestHelper helper) {
        var hub = new BlockPos(2, 2, 2);
        var left = hub.west();
        var right = hub.east();
        var computers = new HostStack[2];
        helper.setBlock(hub, ModContent.NETWORK_SWITCH);
        helper.setBlock(left, ModContent.NETWORK_INTERFACE);
        helper.setBlock(right, ModContent.NETWORK_INTERFACE);
        helper.startSequence()
                .thenExecuteAfter(WAIT, () -> {
                    clear(helper, left, "no computer");
                    computers[0] = host(helper, 7111, left, null);
                })
                .thenExecuteAfter(LONG, () -> {
                    shows(helper, left, Lights.FAULT, "nic_no_address");
                    fixed(computers[0], "10.62.0.1");
                })
                .thenExecuteAfter(WAIT, () -> {
                    clear(helper, left, "addressed");
                    computers[1] = host(helper, 7112, right, "10.62.0.1");
                })
                .thenExecuteAfter(WAIT, () -> {
                    var lights = Network.service(helper).lights();
                    var taken = lights.condition(Network.pos(helper, left)) != null ? left : right;
                    shows(helper, taken, Lights.FAULT, "address_conflict");
                    fixed(computers[1], "10.62.0.2");
                })
                .thenExecuteAfter(WAIT, () -> {
                    clear(helper, left, "conflict gone");
                    clear(helper, right, "conflict gone");
                    Network.clear(helper, hub, left, right);
                })
                .thenSucceed();
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 600)
    public void radioAndBackboneReasons(GameTestHelper helper) {
        var hub = new BlockPos(2, 2, 2);
        var point = hub.west();
        var near = hub.east();
        var far = hub.south();
        var router = hub.north();
        helper.setBlock(hub, ModContent.NETWORK_SWITCH);
        helper.setBlock(point, ModContent.ACCESS_POINT);
        helper.setBlock(near, ModContent.BACKBONE_TERMINAL);
        helper.startSequence()
                .thenExecuteAfter(WAIT, () -> {
                    shows(helper, point, Lights.SETUP, "radio_no_router");
                    shows(helper, near, Lights.SETUP, "backbone_unpaired");
                    helper.setBlock(router, ModContent.ROUTER);
                    helper.setBlock(far, ModContent.BACKBONE_TERMINAL);
                    var service = Network.service(helper);
                    var a = Network.pos(helper, near);
                    var b = Network.pos(helper, far);
                    service.changeSettings(a, Map.of(DeviceSettings.PAIR, b.toString()));
                    service.changeSettings(b, Map.of(DeviceSettings.PAIR, a.toString()));
                })
                .thenExecuteAfter(WAIT, () -> {
                    clear(helper, point, "router added");
                    clear(helper, near, "paired");
                    // The partner forgets this one, as when it was replaced while this chunk was away.
                    Network.service(helper).changeSettings(Network.pos(helper, far),
                            Map.of(DeviceSettings.PAIR, Network.pos(helper, point).toString()));
                })
                .thenExecuteAfter(WAIT, () -> {
                    shows(helper, near, Lights.FAULT, "backbone_lost");
                    Network.service(helper).changeSettings(Network.pos(helper, far),
                            Map.of(DeviceSettings.PAIR, Network.pos(helper, near).toString()));
                })
                .thenExecuteAfter(WAIT, () -> {
                    clear(helper, near, "paired again");
                    Network.clear(helper, hub, point, near, far, router);
                })
                .thenSucceed();
    }

    // Takes every name out of the registry for a moment, so it runs alone.
    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 400, batch = "condition_registry")
    public void registryReasons(GameTestHelper helper) {
        var hub = new BlockPos(2, 2, 2);
        var registry = hub.east();
        var router = hub.west();
        var restore = new ArrayList<java.util.function.BooleanSupplier>();
        helper.setBlock(hub, ModContent.NETWORK_SWITCH);
        helper.setBlock(registry, ModContent.REGISTRY_NODE);
        helper.startSequence()
                .thenExecuteAfter(WAIT, () -> {
                    shows(helper, registry, Lights.SETUP, "registry_no_router");
                    helper.setBlock(router, ModContent.ROUTER);
                    var engine = Network.engine(helper);
                    engine.locked(() -> {
                        for (var domain : List.copyOf(engine.registry().domains())) {
                            restore.add(engine.registry().take(domain));
                        }
                        return null;
                    });
                })
                .thenExecuteAfter(WAIT, () -> {
                    shows(helper, registry, Lights.SETUP, "registry_empty");
                    register(helper, "lights-gt.craft");
                })
                .thenExecuteAfter(WAIT, () -> {
                    clear(helper, registry, "a name registered");
                    var engine = Network.engine(helper);
                    engine.locked(() -> {
                        engine.registry().delete("lights-gt.craft");
                        restore.forEach(java.util.function.BooleanSupplier::getAsBoolean);
                        return null;
                    });
                    Network.clear(helper, hub, registry, router);
                })
                .thenSucceed();
    }

    private static void register(GameTestHelper helper, String name) {
        var engine = Network.engine(helper);
        var keys = Crypto.ed25519KeyPair();
        engine.locked(() -> {
            var registry = engine.registry();
            var session = new RootRegistry.Session();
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

    private static void number(GameTestHelper helper, BlockPos pos, String exchange) {
        var phones = Network.engine(helper).phones();
        phones.configure(phones.hostId(Network.pos(helper, pos)),
                new PhoneConfig("101", null, exchange, null, null));
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 2000)
    public void phoneReasons(GameTestHelper helper) {
        var hub = new BlockPos(2, 2, 2);
        var phone = hub.east();
        var router = hub.west();
        var nic = hub.south();
        var exchange = new HostStack[1];
        var socket = new int[1];
        helper.setBlock(hub, ModContent.NETWORK_SWITCH);
        helper.setBlock(phone, ModContent.PHONE);
        helper.onEachTick(() -> {
            if (socket[0] == 0) return;
            var request = exchange[0].datagramReceive(socket[0]);
            if (request == null) return;
            var asked = (Map<?, ?>) Json.parse(request.data(), 8192);
            var reply = new LinkedHashMap<String, Object>();
            reply.put("v", 1L);
            reply.put("m", "ERROR");
            reply.put("call", asked.get("call"));
            reply.put("seq", asked.get("seq"));
            reply.put("code", "denied");
            exchange[0].datagramSend(socket[0], request.address(), request.port(), Json.writeBytes(reply));
        });
        helper.startSequence()
                .thenExecuteAfter(WAIT, () -> {
                    shows(helper, phone, Lights.SETUP, "phone_number");
                    number(helper, phone, null);
                })
                .thenExecuteAfter(LONG, () -> {
                    shows(helper, phone, Lights.FAULT, "phone_no_address");
                    helper.setBlock(router, ModContent.ROUTER);
                })
                .thenExecuteAfter(LONG, () -> {
                    clear(helper, phone, "addressed");
                    number(helper, phone, "203.0.113.9");
                })
                // An exchange is given 16 seconds to answer.
                .thenExecuteAfter(420, () -> {
                    shows(helper, phone, Lights.FAULT, "phone_unreachable");
                    number(helper, phone, null);
                    helper.setBlock(nic, ModContent.NETWORK_INTERFACE);
                    exchange[0] = host(helper, 7121, nic, null);
                })
                .thenExecuteAfter(LONG, () -> {
                    clear(helper, phone, "no exchange");
                    var address = exchange[0].interfaces().getFirst().address();
                    helper.assertTrue(address != null, "the exchange got no address");
                    socket[0] = exchange[0].datagramOpen(5060).id();
                    number(helper, phone, address.address().toString());
                })
                .thenExecuteAfter(LONG, () -> {
                    shows(helper, phone, Lights.FAULT, "phone_refused");
                    socket[0] = 0;
                    number(helper, phone, null);
                })
                .thenExecuteAfter(WAIT, () -> {
                    clear(helper, phone, "no exchange");
                    Network.clear(helper, hub, phone, router, nic);
                })
                .thenSucceed();
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 600)
    public void faxReasons(GameTestHelper helper) {
        var hub = new BlockPos(2, 2, 2);
        var at = hub.east();
        var player = Players.join(helper, "fax-lights", new BlockPos(2, 2, 4));
        helper.setBlock(hub, ModContent.NETWORK_SWITCH);
        Devices.place(helper, at, ModContent.FAX_MACHINE, player);
        var fax = (FaxBlockEntity) helper.getLevel().getBlockEntity(helper.absolutePos(at));
        var filled = new ArrayList<Integer>();
        helper.startSequence()
                .thenExecuteAfter(WAIT, () -> {
                    shows(helper, at, Lights.SETUP, "fax_number");
                    helper.setBlock(hub, net.minecraft.world.level.block.Blocks.AIR);
                    var inbox = Network.service(helper).faxes().library()
                            .inbox(FaxLibrary.key(Network.pos(helper, at)), 16);
                    helper.assertTrue(inbox.store(new ReceivedFax(UUID.randomUUID().toString(), "201@acme.craft",
                            "200@acme.craft", new FaxDocument("Order", List.of("one")), 0,
                            System.currentTimeMillis(), false)), "not stored");
                })
                .thenExecuteAfter(WAIT, () -> {
                    shows(helper, at, Lights.FAULT, "fax_paper");
                    // Full before there is anything to print with, so that nothing gets printed yet.
                    for (int slot = 0; slot < fax.getContainerSize(); slot++) {
                        if (slot == FaxBlockEntity.PAPER || slot == FaxBlockEntity.INK
                                || slot == FaxBlockEntity.DOCUMENT) {
                            continue;
                        }
                        fax.setItem(slot, new ItemStack(Items.STONE, 64));
                        filled.add(slot);
                    }
                    fax.setItem(FaxBlockEntity.PAPER, new ItemStack(Items.PAPER));
                })
                .thenExecuteAfter(WAIT, () -> {
                    shows(helper, at, Lights.FAULT, "fax_ink");
                    fax.setItem(FaxBlockEntity.INK, new ItemStack(Items.BLACK_DYE));
                })
                .thenExecuteAfter(WAIT, () -> {
                    shows(helper, at, Lights.FAULT, "fax_output");
                    filled.forEach(slot -> fax.setItem(slot, ItemStack.EMPTY));
                })
                .thenExecuteAfter(LONG, () -> {
                    clear(helper, at, "printed");
                    fax.clearContent();
                    Network.clear(helper, at);
                })
                .thenSucceed();
    }

    // Changes the rack limits, which every rack shares, so it runs alone.
    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 600, batch = "condition_racks")
    public void rackReasons(GameTestHelper helper) {
        var service = Network.service(helper);
        var racks = service.racks();
        racks.list().forEach(stale -> racks.remove(stale.pos())); // left by an interrupted run
        // A rack limits its chunk's interfaces only while nobody is near (RackManager, "attended"). Players of tests
        // which have finished stay in the world, so whether one was near decided this test. This batch has no other
        // test, so they can all go.
        var server = helper.getLevel().getServer();
        for (var left : List.copyOf(server.getPlayerList().getPlayers())) {
            dev.trunkline.mod.TrunklineMod.LOG.info("rackReasons: removing {} at {}, chunk distance {}",
                    left.getGameProfile().getName(), left.blockPosition(), left.chunkPosition()
                            .getChessboardDistance(new ChunkPos(helper.absolutePos(new BlockPos(2, 2, 2)))));
            server.getPlayerList().remove(left);
        }
        helper.assertTrue(server.getPlayerList().getPlayers().isEmpty(), "a player is still there");
        var config = service.config().racks;
        var first = new BlockPos(2, 2, 2);
        var second = first.above(2);
        var nic = first.above(4);
        var hub = nic.east();
        helper.assertTrue(new ChunkPos(helper.absolutePos(first)).equals(new ChunkPos(helper.absolutePos(nic))),
                "not one chunk");
        int perPlayer = config.maxPerPlayer;
        int global = config.maxGlobal;
        int interfaces = config.maxInterfaces;
        var dimensions = config.dimensions;
        var computer = (IComputerAccess) Proxy.newProxyInstance(IComputerAccess.class.getClassLoader(),
                new Class<?>[] { IComputerAccess.class }, (self, method, args) -> switch (method.getName()) {
                    case "getID" -> 7131;
                    case "hashCode" -> 7131;
                    case "equals" -> self == args[0];
                    default -> null;
                });
        helper.setBlock(first, ModContent.SERVER_RACK);
        racks.add(Network.pos(helper, first), UUID.randomUUID());
        Runnable again = () -> racks.setEnabled(Network.pos(helper, first), true);
        helper.startSequence()
                .thenExecuteAfter(WAIT, () -> {
                    clear(helper, first, "a working rack");
                    config.maxPerPlayer = 0;
                    again.run();
                })
                .thenExecuteAfter(WAIT, () -> {
                    shows(helper, first, Lights.FAULT, "rack_owner_limit");
                    config.maxPerPlayer = perPlayer;
                    config.maxGlobal = 0;
                    again.run();
                })
                .thenExecuteAfter(WAIT, () -> {
                    shows(helper, first, Lights.FAULT, "rack_server_limit");
                    config.maxGlobal = global;
                    config.dimensions = List.of("minecraft:the_nether");
                    again.run();
                })
                .thenExecuteAfter(WAIT, () -> {
                    shows(helper, first, Lights.FAULT, "rack_dimension");
                    config.dimensions = dimensions;
                    again.run();
                    helper.setBlock(second, ModContent.SERVER_RACK);
                    racks.add(Network.pos(helper, second), UUID.randomUUID());
                })
                .thenExecuteAfter(WAIT, () -> {
                    clear(helper, first, "limits restored");
                    shows(helper, second, Lights.FAULT, "rack_chunk");
                    Network.clear(helper, second);
                    config.maxInterfaces = 0;
                    helper.setBlock(nic, ModContent.NETWORK_INTERFACE);
                    helper.setBlock(hub, ModContent.NETWORK_SWITCH);
                })
                .thenExecuteAfter(WAIT, () -> {
                    clear(helper, nic, "an unused interface in a full rack");
                    service.nics().attach(Network.pos(helper, nic), computer);
                })
                .thenExecuteAfter(WAIT, () -> {
                    shows(helper, nic, Lights.FAULT, "nic_rack");
                    service.nics().detach(Network.pos(helper, nic), computer);
                })
                .thenExecuteAfter(WAIT, () -> {
                    clear(helper, nic, "computer gone");
                    config.maxInterfaces = interfaces;
                    Network.clear(helper, nic, hub, first);
                })
                .thenSucceed();
    }
}
