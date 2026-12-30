package dev.trunkline.gametest;

import static dev.trunkline.gametest.GameTests.EMPTY_STRUCTURE;

import dan200.computercraft.api.lua.IArguments;
import dan200.computercraft.api.lua.LuaFunction;
import dan200.computercraft.api.lua.ObjectArguments;
import dan200.computercraft.api.peripheral.IComputerAccess;
import dev.trunkline.core.service.CustomerBook.Change;
import dev.trunkline.core.security.ComputerRights;
import dev.trunkline.mod.ModContent;
import dev.trunkline.mod.net.Managed;
import dev.trunkline.mod.peripheral.PeripheralBlockEntity;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.level.GameType;

/**
 * Programs control what the screens control: who may call what, the event
 * {@code trunkline_device}, and a provider's program made of nothing but the public API.
 */
public final class ProgramControlGameTests {
    private static final BlockPos COMPUTER = new BlockPos(3, 2, 3);
    private static final BlockPos ROUTER = new BlockPos(4, 2, 3);
    private static final BlockPos HOUSE = new BlockPos(2, 2, 3);
    private static final BlockPos CUSTOMER_NIC = new BlockPos(5, 2, 3);
    private static final BlockPos CUSTOMER = new BlockPos(6, 2, 3);
    private static final BlockPos HOUSE_CABLE = new BlockPos(2, 2, 4);
    private static final BlockPos HOUSE_NIC = new BlockPos(2, 2, 5);
    private static final BlockPos SWITCH = new BlockPos(4, 2, 5);
    private static final String DEVICE = "02:00:00:00:00:01";

    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    /**
     * A computer which is not there: it has an id and keeps what is queued on it. The ids here are far above those
     * which real computers of the test world count up to: one of those shutting down forgets what its id unlocked.
     */
    private static final class Fake {
        final List<Map<?, ?>> events = new ArrayList<>();
        final IComputerAccess access;

        Fake(int id) {
            access = (IComputerAccess) Proxy.newProxyInstance(ProgramControlGameTests.class.getClassLoader(),
                    new Class<?>[] { IComputerAccess.class }, (proxy, method, args) -> switch (method.getName()) {
                        case "getID" -> id;
                        case "getAttachmentName" -> "left";
                        case "queueEvent" -> {
                            if (args[0].equals("trunkline_device")) {
                                events.add((Map<?, ?>) ((Object[]) args[1])[1]);
                            }
                            yield null;
                        }
                        case "hashCode" -> id;
                        case "equals" -> proxy == args[0];
                        default -> null;
                    });
        }

        boolean heard(String action) {
            return events.stream().anyMatch(e -> action.equals(e.get("action")));
        }
    }

    private static dan200.computercraft.api.peripheral.IPeripheral peripheral(GameTestHelper helper, BlockPos at) {
        return ((PeripheralBlockEntity) helper.getLevel().getBlockEntity(helper.absolutePos(at))).peripheral();
    }

    /** A Lua method as a computer calls it; {@code args} fill what is not the computer. */
    private static Object[] call(GameTestHelper helper, BlockPos at, Fake computer, String name, Object... args) {
        var peripheral = peripheral(helper, at);
        for (var method : peripheral.getClass().getMethods()) {
            if (!method.getName().equals(name) || !method.isAnnotationPresent(LuaFunction.class)) continue;
            var types = method.getParameterTypes();
            var values = new Object[types.length];
            int next = 0;
            for (int i = 0; i < types.length; i++) {
                if (types[i] == IComputerAccess.class) values[i] = computer.access;
                else if (types[i] == IArguments.class) values[i] = new ObjectArguments(args);
                else values[i] = args[next++];
            }
            try {
                method.setAccessible(true);
                return (Object[]) method.invoke(peripheral, values);
            } catch (InvocationTargetException e) {
                return new Object[] { null, "error", String.valueOf(e.getCause()) };
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(name, e);
            }
        }
        throw new IllegalStateException("no method " + name);
    }

    private static void ok(GameTestHelper helper, Object[] reply, String what) {
        helper.assertTrue(reply[0] != null, what + " was refused: " + java.util.Arrays.toString(reply));
    }

    private static void fails(GameTestHelper helper, Object[] reply, String code, String what) {
        helper.assertTrue(reply[0] == null && reply.length > 1 && code.equals(reply[1]),
                what + " should be " + code + ": " + java.util.Arrays.toString(reply));
    }

    private static void grant(GameTestHelper helper, BlockPos at, int computer) {
        var engine = Network.engine(helper);
        var id = engine.deviceId(Network.pos(helper, at));
        engine.locked(() -> {
            engine.rights().set(id, computer, Set.of(ComputerRights.SETTINGS));
            return null;
        });
    }

    /**
     * A computer beside a device which has an owner reads what a stranger sees on its screen; the lists need a right
     * or the password. A device nobody owns is open.
     */
    @GameTest(template = EMPTY_STRUCTURE)
    public void anOwnedDeviceShowsAStrangersComputerNoLists(GameTestHelper helper) {
        var owner = Players.join(helper, "read-owner", new BlockPos(1, 2, 1));
        owner.setGameMode(GameType.SURVIVAL);
        var engine = Network.engine(helper);
        Devices.place(helper, ROUTER, ModContent.ROUTER, owner);
        Devices.plainRouter(helper, ROUTER);
        Devices.place(helper, SWITCH, ModContent.NETWORK_SWITCH, owner);
        var none = new Fake(1_000_084);
        var allowed = new Fake(1_000_085);
        var keyed = new Fake(1_000_086);
        engine.host(1_000_084);
        grant(helper, ROUTER, 1_000_085);
        helper.startSequence()
                .thenExecuteAfter(3, () -> {
                    var info = (Map<?, ?>) call(helper, ROUTER, none, "info")[0];
                    helper.assertTrue("read-owner".equals(info.get("owner")) || info.containsKey("password"),
                            "what the screen shows is in info: " + info);
                    for (var hidden : List.of("role", "nat", "counters", "approval")) {
                        helper.assertTrue(!info.containsKey(hidden), "info shows " + hidden + ": " + info);
                    }
                    ok(helper, call(helper, ROUTER, none, "diagnose", new Object[0]), "diagnose");
                    var ports = (List<?>) call(helper, ROUTER, none, "ports")[0];
                    for (var port : ports) {
                        var table = (Map<?, ?>) port;
                        helper.assertTrue(table.containsKey("side") && !table.containsKey("address")
                                && !table.containsKey("devices") && !table.containsKey("rxBytes"),
                                "a port as a stranger sees it: " + table);
                    }
                    for (var list : List.of("rules", "neighbours")) {
                        fails(helper, call(helper, ROUTER, none, list), "denied", list);
                    }
                    var refused = call(helper, ROUTER, none, "devices");
                    fails(helper, refused, "denied", "devices");
                    helper.assertTrue(String.valueOf(refused[2]).contains("requestAccess"), "what to do: " + refused[2]);
                    fails(helper, call(helper, ROUTER, none, "routes"), "denied", "routes");
                    ok(helper, call(helper, ROUTER, allowed, "devices"), "devices with a right");
                    ok(helper, call(helper, ROUTER, allowed, "rules"), "rules with a right");
                    fails(helper, call(helper, SWITCH, none, "devices"), "denied", "a switch's devices");
                    ok(helper, call(helper, SWITCH, none, "ports"), "a switch's sides");
                    ok(helper, call(helper, SWITCH, none, "info"), "a switch's info");

                    engine.setDevicePassword(Network.pos(helper, ROUTER), bytes("read-secret"));
                    fails(helper, call(helper, ROUTER, none, "ports"), "denied", "ports of a locked router");
                    ok(helper, call(helper, ROUTER, keyed, "unlock", "read-secret"), "unlock");
                    ok(helper, call(helper, ROUTER, keyed, "devices"), "devices with the password");
                    ok(helper, call(helper, ROUTER, keyed, "routes"), "routes with the password");

                    // Nobody's device, and no password: open as ever.
                    helper.setBlock(SWITCH, net.minecraft.world.level.block.Blocks.AIR);
                    helper.setBlock(SWITCH, ModContent.NETWORK_SWITCH);
                })
                .thenExecuteAfter(3, () -> {
                    ok(helper, call(helper, SWITCH, none, "devices"), "the devices of a switch nobody owns");
                    owner.connection.disconnect(net.minecraft.network.chat.Component.literal("done"));
                })
                .thenSucceed();
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void rightsOfWhatProgramsChange(GameTestHelper helper) {
        var owner = Players.join(helper, "program-owner", new BlockPos(1, 2, 1));
        owner.setGameMode(GameType.SURVIVAL);
        var engine = Network.engine(helper);
        Devices.place(helper, ROUTER, ModContent.ROUTER, owner);
        Devices.plainRouter(helper, ROUTER);
        Devices.place(helper, HOUSE, ModContent.ROUTER, owner);
        Devices.place(helper, SWITCH, ModContent.NETWORK_SWITCH, owner);
        var node = Network.pos(helper, ROUTER);
        var house = Network.pos(helper, HOUSE);
        var none = new Fake(1_000_081);
        var keyed = new Fake(1_000_082);
        var allowed = new Fake(1_000_083);
        var home = new Fake(1_000_084);

        // Without a password nothing can be changed, and the refusal says why.
        var reply = call(helper, ROUTER, none, "setDevice", DEVICE, Map.of("name", "x"));
        fails(helper, reply, "denied", "a change without a password");
        helper.assertTrue(String.valueOf(reply[2]).contains("no password yet"), "why: " + reply[2]);

        engine.setDevicePassword(node, bytes("pw"));
        engine.setDevicePassword(Network.pos(helper, SWITCH), bytes("pw"));
        for (var name : List.of("devices", "neighbours", "routes")) {
            fails(helper, call(helper, ROUTER, none, name), "denied", "a stranger's " + name);
        }
        fails(helper, call(helper, ROUTER, none, "set", Map.of("ownerOnly", true)), "denied", "a stranger");

        // The password: management, but not the owner's two switches.
        engine.keepUnlocked(1_000_082, node);
        ok(helper, call(helper, ROUTER, keyed, "set", Map.of("ownerOnly", true)), "protecting");
        fails(helper, call(helper, ROUTER, keyed, "set", Map.of("ownerOnly", false)), "denied",
                "the password alone turning protection off");
        fails(helper, call(helper, ROUTER, keyed, "set", Map.of("managed", false)), "denied", "the password alone managing");
        helper.assertTrue(engine.removalProtected(node), "protection was lost");

        // The owner's right.
        grant(helper, ROUTER, 1_000_083);
        ok(helper, call(helper, ROUTER, allowed, "set", Map.of("ownerOnly", false)), "with the right");
        helper.assertTrue(!engine.removalProtected(node), "still protected");

        // A new password keeps its setter unlocked and is never a managed router's home password.
        ok(helper, call(helper, ROUTER, keyed, "set", Map.of("password", "other")), "a new password");
        helper.assertTrue(engine.checkDevicePassword(node, bytes("other")) && engine.isUnlocked(1_000_082, node),
                "the password, or the computer is locked out");

        // All fields or none.
        ok(helper, call(helper, ROUTER, keyed, "setPort", "north", Map.of("address", "10.77.0.1/24")), "a port");
        fails(helper, call(helper, ROUTER, keyed, "setDevice", DEVICE,
                Map.of("name", "kept?", "address", "10.77.0.1", "blocked", true)), "invalid", "the router's address");
        helper.assertTrue(engine.router(node).records().isEmpty() && engine.router(node).barred().isEmpty(),
                "half of a refused change was applied");
        fails(helper, call(helper, ROUTER, keyed, "setPort", "north",
                Map.of("name", "x".repeat(33), "enabled", false)), "invalid", "a long port name");
        helper.assertTrue(engine.router(node).ports().get(2).config().enabled(), "half of a port change");

        // A device which is away: named, reserved and blocked, then forgotten and put back.
        ok(helper, call(helper, ROUTER, keyed, "setDevice", DEVICE,
                Map.of("name", "Till", "address", "10.77.0.9", "blocked", true)), "an absent device");
        var row = (Map<?, ?>) call(helper, ROUTER, keyed, "device", DEVICE)[0];
        helper.assertTrue("Till".equals(row.get("name")) && "10.77.0.9".equals(row.get("address"))
                && Boolean.TRUE.equals(row.get("blocked")) && "away".equals(row.get("kind")), "the row " + row);
        var was = (Map<?, ?>) call(helper, ROUTER, keyed, "setDevice", DEVICE, false)[0];
        helper.assertTrue("Till".equals(was.get("name")) && "10.77.0.9".equals(was.get("address")), "was " + was);
        fails(helper, call(helper, ROUTER, keyed, "device", DEVICE), "not_found", "a forgotten device");

        // The budget: forty at once, then no more until time has passed. Refused calls do not count.
        int done = 0;
        while (done < 100 && call(helper, SWITCH, unlocked(helper, SWITCH, 1_000_085), "set", Map.of("name", "a"))[0] != null) done++;
        helper.assertTrue(done == 40, "changes at once: " + done);
        fails(helper, call(helper, SWITCH, unlocked(helper, SWITCH, 1_000_085), "set", Map.of("name", "b")), "rate_limited",
                "the next one");

        // The home password of a managed router: the home side only.
        engine.setDevicePassword(house, bytes("provider"));
        Managed.set(Network.service(helper), house, true, "welcome");
        helper.assertTrue(engine.unlockDevice(1_000_084, house, bytes("welcome")), "the home password");
        ok(helper, call(helper, HOUSE, home, "devices"), "the home's devices");
        ok(helper, call(helper, HOUSE, home, "setDevice", DEVICE, Map.of("name", "TV")), "naming at home");
        ok(helper, call(helper, HOUSE, home, "info"), "who controls");
        for (var refused : List.of("routes", "neighbours")) {
            fails(helper, call(helper, HOUSE, home, refused), "denied", "the home password's " + refused);
        }
        fails(helper, call(helper, HOUSE, home, "set", Map.of("password", "mine")), "denied", "the password");
        fails(helper, call(helper, HOUSE, home, "set", Map.of("managed", false)), "denied", "managing");
        engine.keepUnlocked(1_000_082, house);
        fails(helper, call(helper, HOUSE, keyed, "set", Map.of("password", "welcome")), "invalid",
                "the home password as the device password");
        grant(helper, HOUSE, 1_000_083);
        fails(helper, call(helper, HOUSE, allowed, "set", Map.of("ownerOnly", false)), "conflict",
                "a managed router unprotected");

        owner.leave();
        Network.clear(helper, ROUTER, HOUSE, SWITCH);
        helper.succeed();
    }

    /** Fails if a table is in the result twice; a program could not write such a result as JSON. */
    private static void separate(GameTestHelper helper, Object value, Set<Object> seen, String what) {
        Iterable<?> inside;
        if (value instanceof Map<?, ?> map) inside = map.values();
        else if (value instanceof java.util.Collection<?> collection) inside = collection;
        else if (value instanceof Object[] array) inside = List.of(array);
        else return;
        helper.assertTrue(seen.add(value), what + " has one table twice: " + value);
        for (var each : inside) separate(helper, each, seen, what);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void noTableIsInAResultTwice(GameTestHelper helper) {
        var owner = Players.join(helper, "table-owner", new BlockPos(1, 2, 1));
        Devices.place(helper, ROUTER, ModContent.ROUTER, owner);
        Devices.place(helper, SWITCH, ModContent.NETWORK_SWITCH, owner);
        Devices.place(helper, HOUSE, ModContent.ACCESS_POINT, owner);
        // The lists of an owned device are for who has a right or the password.
        var computer = unlocked(helper, ROUTER, 1_000_086);
        unlocked(helper, SWITCH, 1_000_086);
        unlocked(helper, HOUSE, 1_000_086);
        var calls = Map.of(ROUTER, List.of("rules", "info", "devices", "ports", "access"),
                SWITCH, List.of("info", "devices", "ports", "access"),
                HOUSE, List.of("info", "devices", "access"));
        calls.forEach((at, names) -> {
            for (var name : names) {
                var reply = call(helper, at, computer, name);
                ok(helper, reply, name);
                separate(helper, reply, java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>()), name);
            }
        });
        owner.leave();
        Network.clear(helper, ROUTER, SWITCH, HOUSE);
        helper.succeed();
    }

    private static Fake unlocked(GameTestHelper helper, BlockPos at, int id) {
        Network.engine(helper).keepUnlocked(id, Network.pos(helper, at));
        return new Fake(id);
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 600, batch = "device_events")
    public void whoHearsOfADevice(GameTestHelper helper) {
        var owner = Players.join(helper, "event-owner", new BlockPos(1, 2, 1));
        owner.setGameMode(GameType.SURVIVAL);
        var engine = Network.engine(helper);
        Devices.place(helper, HOUSE, ModContent.ROUTER, owner);
        helper.setBlock(HOUSE_CABLE, ModContent.COPPER_CABLE);
        var house = Network.pos(helper, HOUSE);
        engine.setDevicePassword(house, bytes("provider"));
        Managed.set(Network.service(helper), house, true, "welcome");
        var manager = new Fake(1_000_091);
        var home = new Fake(1_000_092);
        var stranger = new Fake(1_000_093);
        engine.keepUnlocked(1_000_091, house);
        helper.assertTrue(engine.unlockDevice(1_000_092, house, bytes("welcome")), "the home password");
        var router = peripheral(helper, HOUSE);
        for (var computer : List.of(manager, home, stranger)) router.attach(computer.access);
        var values = new LinkedHashMap<String, String>();

        helper.startSequence()
                .thenExecuteAfter(30, () -> {
                    helper.setBlock(HOUSE_NIC, ModContent.NETWORK_INTERFACE);
                    values.put("id", engine.deviceId(Network.pos(helper, HOUSE_NIC)).toString());
                    // A computer which is off but has its address by hand is there all the same.
                    engine.attachNic(9301, "eth0", Network.pos(helper, HOUSE_NIC));
                    engine.host(9301).configureStatic("eth0",
                            dev.trunkline.core.addr.Cidr.parse("192.168.1.50/24"), null, List.of());
                })
                .thenWaitUntil(() -> helper.assertTrue(manager.heard("joined") && home.heard("joined"), "no join"))
                .thenExecute(() -> ok(helper, call(helper, HOUSE, home, "setDevice", values.get("id"),
                        Map.of("name", "TV", "blocked", true)), "blocking at home"))
                .thenWaitUntil(() -> helper.assertTrue(manager.heard("blocked") && manager.heard("named")
                        && home.heard("blocked"), "no block"))
                .thenExecute(() -> engine.setDevicePassword(house, bytes("changed")))
                .thenExecute(() -> engine.keepUnlocked(1_000_091, house))
                .thenWaitUntil(() -> helper.assertTrue(manager.heard("password"), "no password event"))
                .thenExecute(() -> helper.setBlock(HOUSE_NIC, net.minecraft.world.level.block.Blocks.AIR))
                .thenWaitUntil(() -> helper.assertTrue(manager.heard("left") && home.heard("left"), "no leave"))
                .thenExecute(() -> {
                    helper.assertTrue(!home.heard("password"), "the home password heard the provider's: " + home.events);
                    helper.assertTrue(stranger.events.isEmpty(), "a stranger heard " + stranger.events);
                    var by = manager.events.stream().filter(e -> "blocked".equals(e.get("action"))).findFirst()
                            .orElseThrow().get("by");
                    helper.assertTrue(Integer.valueOf(1_000_092).equals(by), "by " + by);
                    for (var computer : List.of(manager, home, stranger)) router.detach(computer.access);
                    engine.detachNic(9301, "eth0");
                    owner.leave();
                    Network.clear(helper, HOUSE, HOUSE_CABLE);
                })
                .thenSucceed();
    }

    /** A computer which manages the device there and listens. */
    private static Fake listener(GameTestHelper helper, BlockPos at, int id) {
        var computer = unlocked(helper, at, id);
        peripheral(helper, at).attach(computer.access);
        return computer;
    }

    private static boolean heard(Fake computer, String action, String deviceId) {
        return computer.events.stream()
                .anyMatch(e -> action.equals(e.get("action")) && deviceId.equals(e.get("deviceId")));
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 800, batch = "device_events")
    public void aCustomersHouseJoinsAndLeavesItsProvidersLine(GameTestHelper helper) {
        var access = new BlockPos(1, 2, 1);
        var street = new BlockPos(2, 2, 1);
        var end = new BlockPos(3, 2, 1);
        var home = new BlockPos(3, 2, 2);
        var owner = Players.join(helper, "line-isp", new BlockPos(1, 2, 3));
        owner.setGameMode(GameType.SURVIVAL);
        var engine = Network.engine(helper);
        Devices.place(helper, access, ModContent.ROUTER, owner);
        Network.service(helper).changeSettings(Network.pos(helper, access), Map.of("role", "access"));
        helper.setBlock(street, ModContent.COPPER_CABLE);
        helper.setBlock(end, ModContent.COPPER_CABLE);
        var listening = listener(helper, access, 1_000_094);
        var house = new String[1];
        Runnable place = () -> {
            Devices.place(helper, home, ModContent.ROUTER, owner);
            house[0] = engine.deviceId(Network.pos(helper, home)).toString();
        };
        helper.startSequence()
                .thenExecuteAfter(30, place)
                .thenWaitUntil(() -> helper.assertTrue(heard(listening, "joined", house[0]), "no house"))
                .thenExecute(() -> {
                    var joined = listening.events.stream().filter(e -> house[0].equals(e.get("deviceId")))
                            .findFirst().orElseThrow();
                    helper.assertTrue("house".equals(joined.get("kind")) && joined.get("address") != null,
                            "the house " + joined);
                    listening.events.clear();
                    helper.setBlock(end, net.minecraft.world.level.block.Blocks.AIR);
                })
                .thenWaitUntil(() -> helper.assertTrue(heard(listening, "left", house[0]), "cable pulled"))
                .thenExecute(() -> {
                    listening.events.clear();
                    helper.setBlock(end, ModContent.COPPER_CABLE);
                })
                .thenWaitUntil(() -> helper.assertTrue(heard(listening, "joined", house[0]), "cable back"))
                .thenExecute(() -> {
                    listening.events.clear();
                    helper.setBlock(home, net.minecraft.world.level.block.Blocks.AIR);
                })
                .thenWaitUntil(() -> helper.assertTrue(heard(listening, "left", house[0]), "router removed"))
                .thenExecute(() -> {
                    listening.events.clear();
                    place.run();
                })
                .thenWaitUntil(() -> helper.assertTrue(heard(listening, "joined", house[0]), "router put back"))
                .thenExecute(() -> {
                    peripheral(helper, access).detach(listening.access);
                    owner.leave();
                    Network.clear(helper, access, street, end, home);
                })
                .thenSucceed();
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 800, batch = "device_leases")
    public void aComputerWhichIsOffLeavesWhenItsLeaseEnds(GameTestHelper helper) {
        var owner = Players.join(helper, "lease-owner", new BlockPos(1, 2, 1));
        owner.setGameMode(GameType.SURVIVAL);
        var engine = Network.engine(helper);
        // Alone in its batch, so that nothing else gets the short lease.
        var usual = engine.limits().dhcpLeaseTicks;
        engine.limits().dhcpLeaseTicks = 200;
        Devices.place(helper, ROUTER, ModContent.ROUTER, owner);
        Devices.plainRouter(helper, ROUTER);
        helper.setBlock(CUSTOMER_NIC, ModContent.NETWORK_INTERFACE);
        engine.host(9401).start();
        engine.attachNic(9401, "eth0", Network.pos(helper, CUSTOMER_NIC));
        var id = engine.deviceId(Network.pos(helper, CUSTOMER_NIC)).toString();
        var listening = listener(helper, ROUTER, 1_000_095);
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(engine.router(Network.pos(helper, ROUTER)).leases().stream()
                        .anyMatch(l -> l.lease().client().toString().equals(id)), "no lease"))
                .thenExecuteAfter(40, () -> {
                    listening.events.clear();
                    engine.host(9401).stop();
                })
                .thenExecuteAfter(60, () -> helper.assertTrue(!heard(listening, "left", id),
                        "left while it still holds its address"))
                .thenWaitUntil(() -> helper.assertTrue(heard(listening, "left", id), "still there"))
                .thenExecute(() -> {
                    engine.limits().dhcpLeaseTicks = usual;
                    peripheral(helper, ROUTER).detach(listening.access);
                    engine.detachNic(9401, "eth0");
                    owner.leave();
                    Network.clear(helper, ROUTER, CUSTOMER_NIC);
                })
                .thenSucceed();
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 800, batch = "device_events")
    public void protectionRequestsRefusalsFloodsAndWhoDidIt(GameTestHelper helper) {
        var owner = Players.join(helper, "news-owner", new BlockPos(4, 2, 4));
        owner.setGameMode(GameType.SURVIVAL);
        var engine = Network.engine(helper);
        var service = Network.service(helper);
        Devices.place(helper, ROUTER, ModContent.ROUTER, owner);
        Devices.plainRouter(helper, ROUTER);
        var node = Network.pos(helper, ROUTER);
        var listening = new Fake[1];
        var stranger = new Fake(1_000_097);
        var newcomer = new String[1];
        helper.startSequence()
                .thenExecute(() -> {
                    peripheral(helper, ROUTER).attach(stranger.access);
                    engine.setApproval(node, true);
                })
                // Nobody who may hear: nothing is worked out.
                .thenExecuteAfter(50, () -> {
                    helper.assertTrue(dev.trunkline.mod.peripheral.DeviceWatch.looks(node) == 0,
                            "looked for a stranger");
                    listening[0] = listener(helper, ROUTER, 1_000_096);
                })
                .thenExecuteAfter(30, () -> {
                    helper.assertTrue(dev.trunkline.mod.peripheral.DeviceWatch.looks(node) > 0, "not looked at");
                    ok(helper, call(helper, ROUTER, listening[0], "set", Map.of("ownerOnly", true)),
                            "protecting");
                })
                .thenWaitUntil(() -> helper.assertTrue(listening[0].heard("protection"), "no protection"))
                .thenExecute(() -> engine.locked(() -> {
                    engine.rights().request(engine.deviceId(node), 1_000_098, "billing", Set.of(ComputerRights.LINES));
                    return null;
                }))
                .thenWaitUntil(() -> helper.assertTrue(listening[0].heard("requested"), "no request"))
                .thenExecute(() -> {
                    helper.setBlock(CUSTOMER_NIC, ModContent.NETWORK_INTERFACE);
                    newcomer[0] = engine.deviceId(Network.pos(helper, CUSTOMER_NIC)).toString();
                    engine.attachNic(9601, "eth0", Network.pos(helper, CUSTOMER_NIC));
                    engine.host(9601).configureStatic("eth0",
                            dev.trunkline.core.addr.Cidr.parse("10.66.0.5/24"), null, List.of());
                })
                .thenWaitUntil(() -> helper.assertTrue(heard(listening[0], "joined", newcomer[0]), "no newcomer"))
                .thenExecute(() -> ok(helper, call(helper, ROUTER, listening[0], "setDevice", newcomer[0],
                        Map.of("approved", false)), "refusing"))
                .thenWaitUntil(() -> helper.assertTrue(heard(listening[0], "refused", newcomer[0]), "no refusal"))
                // A screen's change says "player".
                .thenExecuteAfter(30, () -> {
                    listening[0].events.clear();
                    helper.assertTrue(service.screens().open(owner, helper.absolutePos(ROUTER)) != null, "no screen");
                    var view = (dev.trunkline.mod.gui.screen.RouterView) service.screens().current(owner);
                    var done = service.screens().act(owner, helper.absolutePos(ROUTER), view.revision(),
                            new dev.trunkline.mod.gui.screen.ScreenAction.SetName("Exchange"));
                    helper.assertTrue(done.ok(), "not renamed " + done);
                })
                .thenWaitUntil(() -> helper.assertTrue(listening[0].events.stream().anyMatch(
                        e -> "named".equals(e.get("action")) && "player".equals(e.get("by"))),
                        "no name by a player: " + listening[0].events))
                // Twenty at once: fifteen, and one which sums up the rest.
                .thenExecuteAfter(30, () -> {
                    listening[0].events.clear();
                    var router = engine.router(node);
                    for (int i = 0; i < 20; i++) {
                        router.change(dev.trunkline.core.addr.DeviceId.parse("02:00:00:00:01:%02x".formatted(i)), new Change().blocked(true));
                    }
                })
                .thenWaitUntil(() -> helper.assertTrue(listening[0].heard("many"), "no sum"))
                .thenExecute(() -> {
                    var many = listening[0].events.get(listening[0].events.size() - 1);
                    helper.assertTrue(listening[0].events.size() == 16 && Integer.valueOf(5).equals(many.get("count")),
                            "the flood " + listening[0].events.size() + " " + many);
                    // Seventy devices are two pages.
                    var router = engine.router(node);
                    for (int i = 0; i < 70; i++) {
                        router.change(dev.trunkline.core.addr.DeviceId
                                .parse("02:00:00:00:02:%02x".formatted(i)), new Change().name("n" + i));
                    }
                    var one = (Map<?, ?>) call(helper, ROUTER, listening[0], "devices")[0];
                    var two = (Map<?, ?>) call(helper, ROUTER, listening[0], "devices", Map.of("page", 2.0))[0];
                    int total = (Integer) one.get("total");
                    helper.assertTrue(total > 64 && Integer.valueOf(2).equals(two.get("pages"))
                            && ((List<?>) one.get("devices")).size() == 64
                            && ((List<?>) two.get("devices")).size() == total - 64, "pages " + one.get("total"));
                    var ids = new java.util.HashSet<>();
                    for (var page : List.of(one, two)) {
                        for (var each : (List<?>) page.get("devices")) ids.add(((Map<?, ?>) each).get("deviceId"));
                    }
                    helper.assertTrue(ids.size() == total, "a device twice or not at all");
                    fails(helper, call(helper, ROUTER, listening[0], "devices", Map.of("page", 3.0)), "invalid", "a third page");
                    for (var computer : List.of(listening[0], stranger)) {
                        peripheral(helper, ROUTER).detach(computer.access);
                    }
                    helper.assertTrue(dev.trunkline.mod.peripheral.DeviceWatch.looks(node) == -1, "still watched");
                    engine.detachNic(9601, "eth0");
                    owner.leave();
                    Network.clear(helper, ROUTER, CUSTOMER_NIC);
                })
                .thenSucceed();
    }

    /** A router and 250 computers with addresses, in the network only, far from every test. */
    @GameTest(template = EMPTY_STRUCTURE, batch = "device_measure")
    public void oneCheckOfARouterWith250Devices(GameTestHelper helper) {
        var engine = Network.engine(helper);
        var service = Network.service(helper);
        var at = Network.pos(helper, BlockPos.ZERO);
        int x = at.x() + 100_000, y = 100, z = at.z() + 100_000;
        var router = new dev.trunkline.core.graph.NodePos(at.dim(), x, y, z);
        engine.put(dev.trunkline.core.graph.NodeSpec.device(router, dev.trunkline.core.graph.NodeKind.ROUTER));
        var placed = new ArrayList<dev.trunkline.core.graph.NodePos>();
        placed.add(router);
        for (int i = 1; i <= 250; i++) {
            var cable = new dev.trunkline.core.graph.NodePos(at.dim(), x + i, y, z);
            engine.put(dev.trunkline.core.graph.NodeSpec.cable(cable, dev.trunkline.core.graph.Medium.FIBER));
            var nic = new dev.trunkline.core.graph.NodePos(at.dim(), x + i, y + 1, z);
            engine.put(dev.trunkline.core.graph.NodeSpec.device(nic, dev.trunkline.core.graph.NodeKind.NIC));
            engine.attachNic(20_000 + i, "eth0", nic);
            engine.host(20_000 + i).configureStatic("eth0",
                    dev.trunkline.core.addr.Cidr.parse("10.88.0." + i + "/24"), null, List.of());
            placed.add(cable);
            placed.add(nic);
        }
        engine.settle();
        var times = new long[41];
        int seen = 0;
        for (int i = 0; i < times.length; i++) {
            long start = System.nanoTime();
            seen = dev.trunkline.mod.peripheral.DeviceWatch.measure(service, router);
            // Two looks and a comparison were made; a second's check is one look and the comparison.
            times[i] = (System.nanoTime() - start) / 2;
        }
        java.util.Arrays.sort(times);
        for (int i = 1; i <= 250; i++) engine.detachNic(20_000 + i, "eth0");
        placed.forEach(engine::remove);
        dev.trunkline.mod.TrunklineMod.LOG.info("device check with {} devices: median {} us, worst {} us", seen,
                times[times.length / 2] / 1000, times[times.length - 1] / 1000);
        helper.assertTrue(seen == 250, "devices seen: " + seen);
        helper.succeed();
    }

    private static String program(String name) {
        try (var in = ProgramControlGameTests.class.getResourceAsStream("/trunkline-apishapes/" + name + ".lua")) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** The test does the first setup and what people do; the program does the rest. */
    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 6000, batch = "provider_program")
    public void aProvidersOwnProgramNeedsNoScreen(GameTestHelper helper) {
        var owner = Players.join(helper, "provider-owner", new BlockPos(1, 2, 1));
        owner.setGameMode(GameType.SURVIVAL);
        var engine = Network.engine(helper);
        Devices.place(helper, ROUTER, ModContent.ROUTER, owner);
        Devices.plainRouter(helper, ROUTER);
        Devices.place(helper, HOUSE, ModContent.ROUTER, owner);
        engine.setDevicePassword(Network.pos(helper, ROUTER), bytes("pw"));
        engine.setDevicePassword(Network.pos(helper, HOUSE), bytes("provider"));
        Managed.set(Network.service(helper), Network.pos(helper, HOUSE), true, "welcome");
        var id = TestComputers.boot(helper, COMPUTER, "computer_normal", program("lib") + program("provider"));
        var customer = new LinkedHashMap<String, Integer>();
        helper.onEachTick(() -> {
            if (!helper.getBlockState(COMPUTER).isAir() && TestComputers.label(helper, COMPUTER).equals("failed")) {
                helper.fail("the program failed: " + TestComputers.read(helper, id, "error.txt"));
            }
        });
        helper.startSequence()
                .thenWaitUntil(LuaPacing.paced(() -> Network.expectLabel(helper, COMPUTER, "at ready")))
                .thenExecute(() -> {
                    go(helper, id, "ready");
                    helper.setBlock(CUSTOMER_NIC, ModContent.NETWORK_INTERFACE);
                    customer.put("id", TestComputers.boot(helper, CUSTOMER, "computer_normal", "sleep(600)"));
                })
                .thenWaitUntil(LuaPacing.paced(() -> Network.expectLabel(helper, COMPUTER, "at unplug")))
                .thenExecute(() -> {
                    go(helper, id, "unplug");
                    Network.clear(helper, CUSTOMER, CUSTOMER_NIC);
                })
                .thenWaitUntil(LuaPacing.paced(() -> Network.expectLabel(helper, COMPUTER, "done")))
                .thenExecute(() -> {
                    owner.leave();
                    Network.clear(helper, COMPUTER, ROUTER, HOUSE);
                })
                .thenSucceed();
    }

    private static void go(GameTestHelper helper, int computer, String stage) {
        var disk = dan200.computercraft.api.ComputerCraftAPI.createSaveDirMount(helper.getLevel().getServer(),
                "computer/" + computer, 1_000_000);
        try (var channel = disk.openFile("go_" + stage, Set.of(java.nio.file.StandardOpenOption.WRITE,
                java.nio.file.StandardOpenOption.CREATE))) {
            channel.write(java.nio.ByteBuffer.wrap("{}".getBytes(StandardCharsets.UTF_8)));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
