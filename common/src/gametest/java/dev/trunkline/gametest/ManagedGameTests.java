package dev.trunkline.gametest;

import static dev.trunkline.gametest.GameTests.EMPTY_STRUCTURE;

import dan200.computercraft.api.lua.IArguments;
import dan200.computercraft.api.lua.LuaFunction;
import dan200.computercraft.api.lua.ObjectArguments;
import dan200.computercraft.api.peripheral.IComputerAccess;
import dev.trunkline.mod.ModContent;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.item.Items;
import net.minecraft.world.InteractionHand;
import net.minecraft.core.Direction;
import dev.trunkline.mod.device.Wrenches;
import dev.trunkline.mod.device.DevicePackets;
import dev.trunkline.mod.block.DeviceBlockEntity;
import dev.trunkline.mod.block.DeviceSettings;
import dev.trunkline.mod.device.DeviceHooks;
import dev.trunkline.mod.gui.Access;
import dev.trunkline.mod.gui.ControlPackets;
import dev.trunkline.mod.gui.LockedPackets;
import dev.trunkline.mod.gui.screen.RouterView;
import dev.trunkline.mod.gui.screen.ScreenPackets;
import dev.trunkline.mod.gui.screen.ScreenAction;
import dev.trunkline.mod.net.Managed;
import dev.trunkline.mod.peripheral.PeripheralBlockEntity;
import dev.trunkline.platform.PayloadSink;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;

/**
 * Managed routers and the removal protection. The provider is the router's owner; the customer is
 * another player who has the home password.
 */
public final class ManagedGameTests {
    private static final BlockPos ACCESS = new BlockPos(1, 2, 1);
    private static final BlockPos STREET = new BlockPos(2, 2, 1);
    private static final BlockPos STREET_END = new BlockPos(3, 2, 1);
    private static final BlockPos HOME = new BlockPos(3, 2, 2);
    private static final BlockPos INSIDE = new BlockPos(3, 2, 3);

    /** What the home password gives, as docs/SECURITY.md lists it. */
    private static final Set<String> HOME_METHODS = Set.of("ports", "setPort", "devices", "device", "setDevice",
            "rules", "setRules", "set");
    /** What any computer beside the router may call; {@code info} says little to a stranger. */
    private static final Set<String> ANYONE_METHODS = Set.of("info", "unlock", "requestAccess", "access");

    private record Sides(Players.Recorder provider, Players.Recorder customer) {
    }

    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    private static Players.Recorder join(GameTestHelper helper, String name) {
        var player = Players.join(helper, name, new BlockPos(3, 2, 5));
        player.setGameMode(GameType.SURVIVAL);
        return player;
    }

    /** An access router, a street cable and a managed home router of the provider's in the customer's house. */
    private static Sides house(GameTestHelper helper, String name) {
        var provider = join(helper, name + "-isp");
        var customer = join(helper, name + "-home");
        Devices.place(helper, ACCESS, ModContent.ROUTER, provider);
        var service = Network.service(helper);
        service.changeSettings(Network.pos(helper, ACCESS), Map.of(DeviceSettings.ROLE, "access"));
        helper.setBlock(STREET, ModContent.COPPER_CABLE);
        helper.setBlock(STREET_END, ModContent.COPPER_CABLE);
        Devices.place(helper, HOME, ModContent.ROUTER, provider);
        helper.setBlock(INSIDE, ModContent.COPPER_CABLE);
        Managed.set(service, Network.pos(helper, HOME), true, "welcome");
        return new Sides(provider, customer);
    }

    private static void done(GameTestHelper helper, Sides sides) {
        sides.provider().leave();
        sides.customer().leave();
        Network.clear(helper, ACCESS, STREET, STREET_END, HOME, INSIDE);
        helper.succeed();
    }

    /** The server's handler of a client's packets of one class. */
    static <T extends CustomPacketPayload> BiConsumer<T, ServerPlayer> handler(
            java.util.function.Consumer<PayloadSink> register, CustomPacketPayload.Type<T> wanted) {
        var found = new Object[1];
        register.accept(new PayloadSink() {
            @Override
            public <P extends CustomPacketPayload> void toClient(CustomPacketPayload.Type<P> type,
                    StreamCodec<? super RegistryFriendlyByteBuf, P> codec) {
            }

            @Override
            public <P extends CustomPacketPayload> void toServer(CustomPacketPayload.Type<P> type,
                    StreamCodec<? super RegistryFriendlyByteBuf, P> codec, BiConsumer<P, ServerPlayer> handle) {
                if (type.equals(wanted)) found[0] = handle;
            }
        });
        @SuppressWarnings("unchecked")
        var out = (BiConsumer<T, ServerPlayer>) found[0];
        return out;
    }

    private static void type(GameTestHelper helper, Players.Recorder player, BlockPos at, String password) {
        handler(LockedPackets::register, LockedPackets.Unlock.TYPE)
                .accept(new LockedPackets.Unlock(helper.absolutePos(at), password, false), player);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void aCustomersScreenIsTheHomeSideAndNothingElse(GameTestHelper helper) {
        var sides = house(helper, "managed-screen");
        var service = Network.service(helper);
        var node = Network.pos(helper, HOME);
        var pos = helper.absolutePos(HOME);
        var customer = sides.customer();

        helper.assertTrue(service.screens().open(customer, pos) == null, "open without the password");
        type(helper, customer, HOME, "wrong");
        helper.assertTrue(Access.may(service, customer, node) == Access.Level.LOCKED, "a wrong password");
        type(helper, customer, HOME, "welcome");
        helper.assertTrue(Access.may(service, customer, node) == Access.Level.HOME, "the home password");
        helper.assertTrue(Access.locked(service, customer, node), "shut out of everything which is not the home side");

        var view = (RouterView) service.screens().current(customer);
        helper.assertTrue(view != null, "no home screen");
        helper.assertTrue(view.routes().isEmpty() && view.computers().isEmpty() && view.customers().isEmpty()
                && view.neighbours().isEmpty() && view.links().isEmpty() && view.deviceId().isEmpty()
                && view.internet().provider().isEmpty(), "the provider's side went out: " + view);
        int wan = view.internet().wanSide();
        helper.assertTrue(wan >= 0 && view.ports().get(wan).address().isEmpty(), "the street side shows: " + view);
        helper.assertTrue(ControlPackets.control(service, customer, pos).homeOnly()
                && !ControlPackets.control(service, customer, pos).owner(), "control");

        var rule = new RouterView.RuleRow("block", "", "", "", 0, 0);
        var allowed = service.screens().act(customer, pos, view.revision(), new ScreenAction.AddRule(-1, rule));
        helper.assertTrue(allowed.ok(), "a rule for the house: " + allowed);
        List<ScreenAction> refused = List.of(new ScreenAction.SetRole("routed", -1),
                new ScreenAction.SetPassword("mine"), new ScreenAction.SetPassword(""),
                new ScreenAction.SetManaged(false, ""), new ScreenAction.SetProvider("7"),
                new ScreenAction.SetName("mine"), new ScreenAction.EnableAll(),
                new ScreenAction.SetAccessRules(true, "", List.of()), new ScreenAction.Trust("02:00:00:00:00:01", true),
                new ScreenAction.SaveRoute("", "10.9.0.0/24", "10.0.0.1", 1), new ScreenAction.ResetPort(wan),
                new ScreenAction.SetSuggestions("a", "b", "c"), new ScreenAction.Answer(1, true),
                new ScreenAction.SetTransitPolicy(true));
        for (var action : refused) {
            var now = service.screens().current(customer);
            var result = service.screens().act(customer, pos, now.revision(), action);
            helper.assertTrue(!result.ok() && result.key().endsWith(".denied"), action + " gave " + result);
        }
        helper.assertTrue(service.engine().managed(node), "still managed");
        service.screens().act(customer, pos, service.screens().current(customer).revision(),
                new ScreenAction.SetHomePassword("changed"));
        helper.assertTrue(service.engine().checkHomePassword(node, bytes("changed")), "the new home password");
        helper.assertTrue(Access.may(service, customer, node) == Access.Level.HOME, "who set it stays in");
        done(helper, sides);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void theProviderGivesAHouseANameServiceAndABlockOnTheScreen(GameTestHelper helper) {
        var provider = join(helper, "lines-isp");
        var customer = join(helper, "lines-home");
        Devices.place(helper, ACCESS, ModContent.ROUTER, provider);
        var service = Network.service(helper);
        var access = Network.pos(helper, ACCESS);
        service.changeSettings(access, Map.of(DeviceSettings.ROLE, "access"));
        service.engine().setApproval(access, true);
        helper.setBlock(STREET, ModContent.COPPER_CABLE);
        helper.setBlock(STREET_END, ModContent.COPPER_CABLE);
        Devices.place(helper, HOME, ModContent.ROUTER, customer);
        helper.runAfterDelay(20, () -> {
            var at = helper.absolutePos(ACCESS);
            service.screens().open(provider, at);
            var view = (RouterView) service.screens().current(provider);
            var waiting = view.waiting().stream().filter(w -> w.house()).findFirst().orElse(null);
            helper.assertTrue(waiting != null && waiting.side() >= 0, "the house waits as a house: " + view.waiting());
            helper.assertTrue(view.customers().size() == 1, "one customer: " + view.customers());
            var house = view.customers().getFirst();
            helper.assertTrue(!house.service() && house.online(), "a house without service: " + house);
            var id = house.id();

            act(helper, provider, at, new ScreenAction.ApproveDevice(id));
            act(helper, provider, at, new ScreenAction.SaveCustomer(id, "Alice", 0, -1, 0, false));
            house = customers(service, provider).getFirst();
            helper.assertTrue(house.name().equals("Alice") && !house.service(), "a name alone is no service: " + house);
            act(helper, provider, at, new ScreenAction.SaveCustomer(id, "Alice", 10_000, 1_000_000, 60, true));
            house = customers(service, provider).getFirst();
            helper.assertTrue(house.state().equals("active") && house.down() == 10_000 && house.up() == 10_000
                    && house.bytes() == 1_000_000 && house.minutes() == 60, "the service: " + house);
            act(helper, provider, at, new ScreenAction.SaveCustomer(id, "Alice B", -2, -2, -2, true));
            house = customers(service, provider).getFirst();
            helper.assertTrue(house.name().equals("Alice B") && house.bytes() == 1_000_000 && house.down() == 10_000,
                    "kept: " + house);
            act(helper, provider, at, new ScreenAction.BlockDevice(id, true));
            var now = (RouterView) service.screens().current(provider);
            helper.assertTrue(now.customers().getFirst().blocked(), "blocked");
            helper.assertTrue(now.devices().stream().noneMatch(d -> d.id().equals(id)),
                    "the house is not a device which is away: " + now.devices());
            act(helper, provider, at, new ScreenAction.BlockDevice(id, false));
            act(helper, provider, at, new ScreenAction.SaveCustomer(id, "Alice B", 0, 0, 0, false));
            helper.assertTrue(!customers(service, provider).getFirst().service(), "the service is taken away");

            provider.leave();
            customer.leave();
            Network.clear(helper, ACCESS, STREET, STREET_END, HOME);
            helper.succeed();
        });
    }

    private static List<RouterView.Customer> customers(dev.trunkline.mod.net.NetworkService service,
            ServerPlayer player) {
        return ((RouterView) service.screens().current(player)).customers();
    }

    private static void act(GameTestHelper helper, ServerPlayer player, BlockPos at, ScreenAction action) {
        var service = Network.service(helper);
        var result = service.screens().act(player, at, service.screens().current(player).revision(), action);
        helper.assertTrue(result.ok(), action + " gave " + result);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void aHomeCustomerGainsNothingByARefusedDevicePassword(GameTestHelper helper) {
        var sides = house(helper, "managed-refused");
        var service = Network.service(helper);
        var node = Network.pos(helper, HOME);
        var pos = helper.absolutePos(HOME);
        var provider = sides.provider();
        var customer = sides.customer();
        service.engine().setDevicePassword(node, bytes("provider"));
        var act = handler(ScreenPackets::register, ScreenPackets.Act.TYPE);
        helper.assertTrue(service.screens().open(customer, pos) == null, "open without a password");
        type(helper, customer, HOME, "welcome");
        helper.assertTrue(Access.may(service, customer, node) == Access.Level.HOME, "the home password");

        // Refused as it is, as outdated, as a removal, as too long: none of these may give anything.
        var tries = new java.util.LinkedHashMap<String, Integer>();
        tries.put("mine", 0);
        tries.put("outdated", 7);
        tries.put("", 0);
        tries.put("x".repeat(200), 0);
        var gained = new ArrayList<String>();
        for (var entry : tries.entrySet()) {
            var view = (RouterView) service.screens().current(customer);
            helper.assertTrue(view != null, "no home screen");
            act.accept(new ScreenPackets.Act(pos, view.revision() - entry.getValue(),
                    new ScreenAction.SetPassword(entry.getKey())), customer);
            if (Access.may(service, customer, node) != Access.Level.HOME) {
                gained.add("'" + entry.getKey() + "'");
                Access.lockNow(service, customer, node);
                service.screens().open(customer, pos);
                type(helper, customer, HOME, "welcome");
            }
        }
        helper.assertTrue(gained.isEmpty(), "management by a refused password: " + gained);
        helper.assertTrue(service.engine().checkDevicePassword(node, bytes("provider")), "the password changed");

        // Whoever manages and changes the password keeps the screen.
        type(helper, provider, HOME, "provider");
        helper.assertTrue(service.screens().open(provider, pos) == null, "typed before asked");
        type(helper, provider, HOME, "provider");
        var view = (RouterView) service.screens().current(provider);
        act.accept(new ScreenPackets.Act(pos, view.revision(), new ScreenAction.SetPassword("new one")), provider);
        helper.assertTrue(service.engine().checkDevicePassword(node, bytes("new one")), "not changed");
        helper.assertTrue(Access.may(service, provider, node) == Access.Level.MANAGE, "who set it stays in");
        service.engine().setDevicePassword(node, null);
        done(helper, sides);
    }

    private static IComputerAccess computer(int id) {
        return (IComputerAccess) Proxy.newProxyInstance(ManagedGameTests.class.getClassLoader(),
                new Class<?>[] { IComputerAccess.class }, (proxy, method, args) -> switch (method.getName()) {
                    case "getID" -> id;
                    case "getAttachmentName" -> "left";
                    default -> null;
                });
    }

    /** Every Lua method, with arguments which get as far as the permission check: its name to what came back. */
    private static Map<String, Object[]> callAll(GameTestHelper helper, int id) {
        var peripheral = ((PeripheralBlockEntity) helper.getLevel().getBlockEntity(helper.absolutePos(HOME)))
                .peripheral();
        var computer = computer(id);
        var out = new java.util.TreeMap<String, Object[]>();
        var methods = java.util.Arrays.asList(peripheral.getClass().getMethods());
        for (var method : methods) {
            if (!method.isAnnotationPresent(LuaFunction.class) || method.getName().equals("unlock")) continue;
            var types = method.getParameterTypes();
            var args = new Object[types.length];
            for (int i = 0; i < types.length; i++) {
                if (types[i] == IComputerAccess.class) args[i] = computer;
                else if (types[i] == IArguments.class) args[i] = arguments(method.getName());
                else if (types[i] == String.class) args[i] = "02:00:00:00:00:01";
                else if (types[i] == boolean.class) args[i] = true;
                else if (types[i] == int.class) args[i] = 5;
                else throw new IllegalStateException(method.toString());
            }
            try {
                method.setAccessible(true);
                out.put(method.getName(), (Object[]) method.invoke(peripheral, args));
            } catch (java.lang.reflect.InvocationTargetException e) {
                // A complaint about the arguments says nothing about permission: the test reports it.
                out.put(method.getName(), new Object[] { "error", String.valueOf(e.getCause()) });
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(method.getName() + ": " + e, e);
            }
        }
        return out;
    }

    private static IArguments arguments(String method) {
        var table = Map.<Object, Object>of();
        return switch (method) {
            case "setPort" -> new ObjectArguments("south", table);
            case "setRoute" -> new ObjectArguments("10.9.0.0/24", false);
            case "set", "setRules", "history" -> new ObjectArguments(table);
            case "diagnose", "devices", "routes" -> new ObjectArguments();
            case "setDevice", "setNeighbour" -> new ObjectArguments("02:00:00:00:00:01", table);
            case "requestAccess" -> new ObjectArguments("x", Map.of(1.0, "lines"));
            case "replaceRoutes" -> new ObjectArguments("x", 1.0, table);
            default -> new ObjectArguments("x", "y");
        };
    }

    private static String show(Object[] reply) {
        return "=" + java.util.Arrays.toString(reply);
    }

    private static boolean denied(Object[] reply) {
        return reply != null && reply.length >= 2 && reply[0] == null && "denied".equals(reply[1]);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void everyLuaMethodKeepsToItsLevel(GameTestHelper helper) {
        var sides = house(helper, "managed-lua");
        var engine = Network.engine(helper);
        var node = Network.pos(helper, HOME);
        // With no device password at all, and with one.
        for (var secured : new boolean[] { false, true }) {
            if (secured) engine.setDevicePassword(node, bytes("provider"));
            var wrong = new ArrayList<String>();
            callAll(helper, 1_000_070).forEach((name, reply) -> {
                if (!ANYONE_METHODS.contains(name) && !denied(reply)) wrong.add(name + show(reply));
            });
            helper.assertTrue(wrong.isEmpty(), "open to any computer: " + wrong);
            helper.assertTrue(engine.unlockDevice(1_000_071, node, bytes("welcome")), "the home password");
            var home = callAll(helper, 1_000_071);
            home.forEach((name, reply) -> {
                if (ANYONE_METHODS.contains(name)) return;
                if (denied(reply) == HOME_METHODS.contains(name)) wrong.add(name + show(reply));
            });
            helper.assertTrue(wrong.isEmpty(), "wrong for the home password: " + wrong);
            helper.assertTrue(engine.managed(node) && engine.removalProtected(node), "still managed");
            engine.setHomePassword(node, bytes("welcome"));
        }
        done(helper, sides);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void onlyTheOwnerRemovesAManagedRouter(GameTestHelper helper) {
        var sides = house(helper, "managed-remove");
        var service = Network.service(helper);
        var node = Network.pos(helper, HOME);
        var pos = helper.absolutePos(HOME);
        var customer = sides.customer();
        var level = helper.getLevel();
        var state = level.getBlockState(pos);

        helper.assertTrue(!DeviceHooks.mayBreak(customer, level, pos), "broken by the customer");
        helper.assertTrue(state.getDestroyProgress(customer, level, pos) == 0, "mined by the customer");
        helper.assertTrue(DeviceHooks.mayBreak(sides.provider(), level, pos), "not broken by the owner");
        helper.assertTrue(state.getDestroyProgress(sides.provider(), level, pos) > 0, "not mined by the owner");
        level.explode(null, pos.getX() + 0.5, pos.getY() + 1.5, pos.getZ() + 0.5, 4, Level.ExplosionInteraction.TNT);
        helper.assertTrue(level.getBlockState(pos).is(ModContent.ROUTER), "blown up");
        // The blast took the cables; the house is put up again for what follows.
        for (var cable : List.of(STREET, STREET_END, INSIDE)) helper.setBlock(cable, ModContent.COPPER_CABLE);
        Devices.place(helper, ACCESS, ModContent.ROUTER, sides.provider());

        // The protection switch is the owner's alone.
        ControlPackets.keep(customer, pos, false);
        helper.assertTrue(service.engine().removalProtected(node), "switched off by the customer");
        service.engine().setDevicePassword(node, bytes("provider"));
        // The customer learns the device password too: it gives management, not ownership.
        service.screens().open(customer, pos);
        type(helper, customer, HOME, "provider");
        ControlPackets.keep(customer, pos, false);
        helper.assertTrue(service.engine().removalProtected(node), "a managed router stays protected");
        Managed.set(service, node, false, "");
        helper.assertTrue(!service.engine().managed(node) && service.engine().removalProtected(node),
                "unmanaged, still protected");
        ControlPackets.keep(customer, pos, false);
        helper.assertTrue(service.engine().removalProtected(node), "the device password is not ownership");
        ControlPackets.keep(sides.provider(), pos, false);
        helper.assertTrue(service.engine().removalProtected(node), "the owner too types the password first");
        service.screens().open(sides.provider(), pos);
        type(helper, sides.provider(), HOME, "provider");
        helper.assertTrue(ControlPackets.keep(sides.provider(), pos, false), "the owner switches it off");
        helper.assertTrue(DeviceHooks.mayBreak(customer, level, pos), "protected after it was switched off");
        done(helper, sides);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void theHomePasswordOpensNoOtherWayIn(GameTestHelper helper) {
        var sides = house(helper, "managed-ways");
        var service = Network.service(helper);
        var node = Network.pos(helper, HOME);
        var pos = helper.absolutePos(HOME);
        var customer = sides.customer();
        service.engine().setDevicePassword(node, bytes("provider"));
        service.screens().open(customer, pos);
        type(helper, customer, HOME, "welcome");
        helper.assertTrue(Access.may(service, customer, node) == Access.Level.HOME, "the home password");
        customer.standAt(helper, new BlockPos(3, 2, 4));
        var level = helper.getLevel();
        var hit = new BlockHitResult(Vec3.atCenterOf(pos), Direction.SOUTH, pos, false);
        var before = level.getBlockState(pos);

        // Wrench: turning and picking up.
        for (var sneaking : new boolean[] { false, true }) {
            customer.setShiftKeyDown(sneaking);
            // The item the test data puts into the wrench tag, as in WrenchGameTests.
            customer.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.DISC_FRAGMENT_5));
            Wrenches.use(customer, level, InteractionHand.MAIN_HAND, hit);
            helper.assertTrue(level.getBlockState(pos).equals(before), "the wrench, sneaking " + sneaking);
        }
        customer.setShiftKeyDown(false);
        // Dye and upgrade.
        var dye = new ItemStack(Items.RED_DYE);
        customer.setItemInHand(InteractionHand.MAIN_HAND, dye);
        before.useItemOn(dye, level, customer, InteractionHand.MAIN_HAND, hit);
        helper.assertTrue(((DeviceBlockEntity) level.getBlockEntity(pos)).accent() < 0 && dye.getCount() == 1, "dyed");
        var upgrade = new ItemStack(ModContent.ROUTER_UPGRADE_ADVANCED);
        customer.setItemInHand(InteractionHand.MAIN_HAND, upgrade);
        upgrade.useOn(new UseOnContext(customer, InteractionHand.MAIN_HAND, hit));
        helper.assertTrue(upgrade.getCount() == 1
                && service.engine().node(node).attribute(DeviceSettings.TIER).equals("basic"), "upgraded");
        // The Reset button.
        handler(DevicePackets::register, DevicePackets.Reset.TYPE).accept(new DevicePackets.Reset(pos), customer);
        helper.assertTrue(service.engine().managed(node), "reset by the customer");
        // Analyzer and command.
        helper.assertTrue(Access.locked(service, customer, node), "what the analyzer asks");
        helper.assertTrue(!customer.type("trunkline diagnose " + pos.getX() + " " + pos.getY() + " " + pos.getZ()),
                "diagnosed by the customer");
        // factoryReset, even by a computer which has the device password.
        helper.assertTrue(service.engine().unlockDevice(1_000_072, node, bytes("provider")), "the device password");
        var reply = callAll(helper, 1_000_072).get("factoryReset");
        // The other calls of that sweep were a manager's and allowed; the protection stays through them.
        helper.assertTrue(denied(reply) && service.engine().removalProtected(node),
                "factory reset of a protected router: " + java.util.Arrays.toString(reply));
        done(helper, sides);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void operatorsAreToldOnceOfAnEarlierSave(GameTestHelper helper) throws java.io.IOException {
        var operator = join(helper, "earlier-op");
        var other = join(helper, "earlier-other");
        operator.operator = true;
        var store = dev.trunkline.mod.persist.WorldStore.open(java.nio.file.Files.createTempDirectory("earlier"));
        var players = java.util.List.<ServerPlayer>of(operator, other);
        operator.messages.clear();
        other.messages.clear();
        dev.trunkline.mod.persist.EarlierSave.tell(store, players);
        helper.assertTrue(operator.messages.isEmpty(), "told of nothing");
        dev.trunkline.mod.persist.EarlierSave.found(store);
        dev.trunkline.mod.persist.EarlierSave.tell(store, players);
        dev.trunkline.mod.persist.EarlierSave.tell(store, players);
        helper.assertTrue(operator.messages.size() == 1 && other.messages.isEmpty(),
                "operator " + operator.messages + ", other " + other.messages);
        store.close();
        operator.leave();
        other.leave();
        helper.succeed();
    }
}
