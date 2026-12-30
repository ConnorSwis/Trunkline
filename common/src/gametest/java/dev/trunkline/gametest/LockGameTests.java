package dev.trunkline.gametest;

import static dev.trunkline.gametest.GameTests.EMPTY_STRUCTURE;

import dev.trunkline.core.host.HostStack;
import dev.trunkline.mod.ModContent;
import dev.trunkline.mod.block.DeviceBlockEntity;
import dev.trunkline.mod.block.DeviceStates;
import dev.trunkline.mod.block.Lights;
import dev.trunkline.mod.device.DeviceVault;
import dev.trunkline.mod.gui.Access;
import dev.trunkline.mod.gui.LockedPackets;
import dev.trunkline.mod.gui.phone.PhoneAction;
import dev.trunkline.mod.gui.phone.PhonePackets;
import dev.trunkline.mod.gui.screen.ScreenAction;
import dev.trunkline.mod.gui.screen.ScreenPackets;
import dev.trunkline.mod.gui.services.ServiceAction;
import dev.trunkline.mod.gui.services.ServicePackets;
import dev.trunkline.mod.gui.Unlocks;
import dev.trunkline.mod.lamp.SignalLampBlock;
import dev.trunkline.mod.locker.LockerAction;
import dev.trunkline.mod.locker.LockerBlockEntity;
import dev.trunkline.mod.locker.LockerPackets;
import dev.trunkline.mod.locker.LockerScreens;
import dev.trunkline.mod.relay.NetworkRelayBlockEntity;
import dev.trunkline.mod.tap.CableTapBlockEntity;
import dev.trunkline.platform.PayloadSink;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.function.BiConsumer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.GameType;

/** Passwords, the locker's key, device approval and the three small blocks. */
public final class LockGameTests {
    private static final BlockPos AT = new BlockPos(3, 2, 3);

    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    private static Players.Recorder join(GameTestHelper helper, String name) {
        var player = Players.join(helper, name, new BlockPos(3, 2, 5));
        player.setGameMode(GameType.SURVIVAL);
        return player;
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void aLockedDeviceShowsNothingToAnybodyUntilTheyTypedThePassword(GameTestHelper helper) {
        var owner = join(helper, "lock-view-a");
        var other = join(helper, "lock-view-b");
        Devices.place(helper, AT, ModContent.ROUTER, owner);
        var service = Network.service(helper);
        var pos = helper.absolutePos(AT);
        var node = Network.pos(helper, AT);
        helper.assertTrue(service.screens().open(owner, pos) != null, "open without a password");

        service.engine().setDevicePassword(node, bytes("secret"));
        for (var player : List.of(owner, other)) {
            helper.assertTrue(Access.may(service, player, node) == Access.Level.LOCKED, "locked for everybody");
            helper.assertTrue(service.screens().open(player, pos) == null, "a view of a locked device");
            helper.assertTrue(service.screens().current(player) == null, "a session of a locked device");
        }
        var entity = (DeviceBlockEntity) helper.getLevel().getBlockEntity(pos);
        var item = DeviceVault.get(helper.getLevel().getServer()).pointer(entity);
        helper.assertTrue(item != null && item.label().isEmpty(), "the item names a locked device: " + item);

        Unlocks.setBy(service, owner, node);
        helper.assertTrue(service.screens().open(owner, pos) != null, "typed, so open");
        helper.assertTrue(Access.may(service, other, node) == Access.Level.LOCKED, "only for who typed it");
        service.engine().setDevicePassword(node, bytes("another"));
        helper.assertTrue(Access.may(service, owner, node) == Access.Level.LOCKED, "a new password locks again");
        service.engine().setDevicePassword(node, null);
        owner.leave();
        other.leave();
        Network.clear(helper, AT);
        helper.succeed();
    }

    /** The server's handler of the locker screen's packets, as a client reaches it. */
    private static BiConsumer<LockerPackets.Act, ServerPlayer> lockerPackets() {
        var found = new Object[1];
        LockerPackets.register(new PayloadSink() {
            @Override
            public <T extends CustomPacketPayload> void toClient(CustomPacketPayload.Type<T> type,
                    StreamCodec<? super RegistryFriendlyByteBuf, T> codec) {
            }

            @Override
            public <T extends CustomPacketPayload> void toServer(CustomPacketPayload.Type<T> type,
                    StreamCodec<? super RegistryFriendlyByteBuf, T> codec, BiConsumer<T, ServerPlayer> handler) {
                found[0] = handler;
            }
        });
        @SuppressWarnings("unchecked")
        var handler = (BiConsumer<LockerPackets.Act, ServerPlayer>) found[0];
        return handler;
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void aLockersKeyAndCodesStayWithItsOwner(GameTestHelper helper) {
        var owner = join(helper, "lock-key-a");
        var other = join(helper, "lock-key-b");
        Devices.place(helper, AT, ModContent.LOCKER, owner);
        var locker = (LockerBlockEntity) helper.getLevel().getBlockEntity(helper.absolutePos(AT));
        locker.setCode(0, "1234");
        var act = lockerPackets();
        var pos = helper.absolutePos(AT);

        LockerScreens.open(owner, locker);
        act.accept(new LockerPackets.Act(pos, new LockerAction.OwnerPage()), owner);
        act.accept(new LockerPackets.Act(pos, new LockerAction.Network()), owner);
        helper.assertTrue(locker.entry().hasNoKey(), "a key was made before anybody asked");
        act.accept(new LockerPackets.Act(pos, new LockerAction.ShowKey()), owner);
        helper.assertTrue(!locker.entry().hasNoKey(), "no key when asked for");
        var view = LockerScreens.view(owner, locker, "", 0, true);
        helper.assertTrue(view.key().isEmpty(), "the key went out unasked");

        LockerScreens.open(other, locker);
        act.accept(new LockerPackets.Act(pos, new LockerAction.ShowKey()), other);
        var theirs = LockerScreens.view(other, locker, "", 0, true);
        helper.assertTrue(!theirs.manage() && theirs.key().isEmpty() && theirs.slots().isEmpty()
                && theirs.address().isEmpty(), "a visitor saw " + theirs);

        locker.entry().setPassword(bytes("secret"));
        helper.assertTrue(!LockerScreens.view(owner, locker, "", 0, true).manage(), "the owner types it too");
        var keypad = LockerScreens.view(other, locker, "", 0, true);
        helper.assertTrue(!keypad.manage() && keypad.slots().isEmpty() && keypad.passwordSet(), "keypad");
        act.accept(new LockerPackets.Act(pos, new LockerAction.OwnerPage()), other);
        helper.assertTrue(!LockerScreens.view(other, locker, "", 0, false).manage(), "asking is not typing");

        owner.leave();
        other.leave();
        Network.clear(helper, AT);
        helper.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void aLockerOpensToTheKeypadAndManageLeadsToTheOwnerPage(GameTestHelper helper) {
        var owner = join(helper, "lock-first-a");
        Devices.place(helper, AT, ModContent.LOCKER, owner);
        var pos = helper.absolutePos(AT);
        var locker = (LockerBlockEntity) helper.getLevel().getBlockEntity(pos);
        var service = Network.service(helper);
        var node = Network.pos(helper, AT);
        var act = lockerPackets();
        for (boolean password : new boolean[] { false, true }) {
            if (password) locker.entry().setPassword(bytes("secret"));
            LockerScreens.open(owner, locker);
            var first = LockerScreens.shown(owner);
            // A password screen in its place would have left no locker session.
            helper.assertTrue(first != null && !first.manage() && first.slots().isEmpty() && first.key().isEmpty()
                    && first.passwordSet(), "keypad " + first);

            act.accept(new LockerPackets.Act(pos, new LockerAction.OwnerPage()), owner);
            if (password) {
                helper.assertTrue(LockerScreens.shown(owner) == null, "no password screen");
                Unlocks.setBy(service, owner, node);
                LockerScreens.open(owner, locker);
                helper.assertTrue(!LockerScreens.shown(owner).manage(), "still the keypad once typed");
                act.accept(new LockerPackets.Act(pos, new LockerAction.OwnerPage()), owner);
            }
            var page = LockerScreens.shown(owner);
            helper.assertTrue(page != null && page.manage(), "owner page " + page);
        }
        owner.leave();
        Network.clear(helper, AT);
        helper.succeed();
    }

    private static <T extends CustomPacketPayload> void send(java.util.function.Consumer<PayloadSink> register,
            CustomPacketPayload.Type<T> type, T payload, ServerPlayer player) {
        ManagedGameTests.handler(register, type).accept(payload, player);
    }

    /**
     * A stranger sends "set the password" on every packet path, at the password prompt and through the survey
     * screen, which is opened in the air and so needs no password: the phone and the like leave room to stand in.
     */
    @GameTest(template = EMPTY_STRUCTURE)
    public void aStrangerGainsNothingByARefusedDevicePassword(GameTestHelper helper) {
        var owner = join(helper, "lock-refused-a");
        var other = join(helper, "lock-refused-b");
        var service = Network.service(helper);
        var blocks = new java.util.LinkedHashMap<String, net.minecraft.world.level.block.Block>();
        blocks.put("router", ModContent.ROUTER);
        blocks.put("radio", ModContent.ACCESS_POINT);
        blocks.put("registry", ModContent.REGISTRY_NODE);
        blocks.put("locker", ModContent.LOCKER);
        blocks.put("phone", ModContent.PHONE);
        var gained = new java.util.ArrayList<String>();
        var passwords = List.of("mine", "", "x".repeat(200));
        for (var device : blocks.entrySet()) {
            var name = device.getKey();
            Devices.place(helper, AT, device.getValue(), owner);
            var pos = helper.absolutePos(AT);
            var node = Network.pos(helper, AT);
            other.standAt(helper, new BlockPos(3, 2, 5));
            // A screen opened while there was no password yet, and still open once there is one.
            openScreen(helper, name, other, pos);
            if (name.equals("locker")) {
                ((LockerBlockEntity) helper.getLevel().getBlockEntity(pos)).entry().setPassword(bytes("secret"));
            } else {
                service.engine().setDevicePassword(node, bytes("secret"));
            }
            for (var password : passwords) {
                sendPassword(name, other, pos, password);
                check(helper, service, other, node, name + " stale screen '" + password + "'", gained);
            }
            // At the prompt, and past its button where there is one.
            openScreen(helper, name, other, pos);
            send(LockedPackets::register, LockedPackets.Unlock.TYPE, new LockedPackets.Unlock(pos, "wrong", false),
                    other);
            send(LockedPackets::register, LockedPackets.Unlock.TYPE, new LockedPackets.Unlock(pos, "", true), other);
            for (var password : passwords) {
                sendPassword(name, other, pos, password);
                check(helper, service, other, node, name + " prompt '" + password + "'", gained);
            }
            // The survey screen, from within the block's space.
            other.standAt(helper, AT);
            helper.assertTrue(other.blockPosition().equals(pos), "not standing there");
            dev.trunkline.mod.gui.services.ServiceScreens.of(service).survey(other);
            for (var password : passwords) {
                send(ServicePackets::register, ServicePackets.Act.TYPE,
                        new ServicePackets.Act(pos, -1, new ServiceAction.SetPassword(password)), other);
                check(helper, service, other, node, name + " survey '" + password + "'", gained);
            }
            Network.clear(helper, AT);
        }
        owner.leave();
        other.leave();
        helper.assertTrue(gained.isEmpty(), "management by a refused password: " + gained);
        helper.succeed();
    }

    private static void check(GameTestHelper helper, dev.trunkline.mod.net.NetworkService service,
            ServerPlayer player, dev.trunkline.core.graph.NodePos node, String what, List<String> gained) {
        if (Access.may(service, player, node) == Access.Level.LOCKED) return;
        gained.add(what);
        Access.lockNow(service, player, node);
    }

    private static void openScreen(GameTestHelper helper, String device, ServerPlayer player, BlockPos pos) {
        var service = Network.service(helper);
        switch (device) {
            case "router", "radio" -> service.screens().open(player, pos);
            case "registry" -> dev.trunkline.mod.gui.services.ServiceScreens.of(service).open(player, pos);
            case "locker" -> LockerScreens.open(player,
                    (LockerBlockEntity) helper.getLevel().getBlockEntity(pos));
            default -> dev.trunkline.mod.gui.phone.PhoneScreens.of(helper.getLevel().getServer())
                    .openDesk(player, pos);
        }
    }

    /** The packet of the device's own screen, with the revision 0, which is outdated or meaningless. */
    private static void sendPassword(String device, ServerPlayer player, BlockPos pos, String password) {
        switch (device) {
            case "router", "radio" -> send(ScreenPackets::register, ScreenPackets.Act.TYPE,
                    new ScreenPackets.Act(pos, 0, new ScreenAction.SetPassword(password)), player);
            case "registry" -> send(ServicePackets::register, ServicePackets.Act.TYPE,
                    new ServicePackets.Act(pos, 0, new ServiceAction.SetPassword(password)), player);
            case "locker" -> send(LockerPackets::register, LockerPackets.Act.TYPE,
                    new LockerPackets.Act(pos, new LockerAction.SetPassword(password)), player);
            default -> send(PhonePackets::register, PhonePackets.DeskAct.TYPE,
                    new PhonePackets.DeskAct(pos, 1, new PhoneAction.SetDevicePassword(password)), player);
        }
    }

    private static boolean addressed(HostStack host) {
        return host.interfaces().getFirst().address() != null;
    }

    private static HostStack computer(GameTestHelper helper, int id, BlockPos pos) {
        helper.setBlock(pos, ModContent.NETWORK_INTERFACE);
        Network.engine(helper).attachNic(id, "eth0", Network.pos(helper, pos));
        return Network.engine(helper).host(id);
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 400)
    public void anUnapprovedDeviceGetsNoAddressThroughRouterAndSwitch(GameTestHelper helper) {
        var owner = join(helper, "lock-gate");
        var router = new BlockPos(1, 2, 3);
        var hub = new BlockPos(4, 2, 3);
        Devices.place(helper, router, ModContent.ROUTER, owner);
        helper.setBlock(router.east(), ModContent.COPPER_CABLE);
        helper.setBlock(router.east(2), ModContent.COPPER_CABLE);
        Devices.place(helper, hub, ModContent.NETWORK_SWITCH, owner);
        helper.setBlock(hub.east(), ModContent.COPPER_CABLE);
        var first = computer(helper, 9401, hub.east().north());
        var behindSwitch = new HostStack[1];
        var beforeSwitch = new HostStack[1];
        var engine = Network.engine(helper);
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(addressed(first), "no address yet"))
                .thenExecute(() -> {
                    engine.setApproval(Network.pos(helper, router), true);
                    engine.setApproval(Network.pos(helper, hub), true);
                    behindSwitch[0] = computer(helper, 9402, hub.east().south());
                    beforeSwitch[0] = computer(helper, 9403, router.east().north());
                })
                .thenIdle(100)
                .thenExecute(() -> {
                    helper.assertTrue(!addressed(behindSwitch[0]), "an address through the switch");
                    helper.assertTrue(!addressed(beforeSwitch[0]), "an address through the router");
                    var id = engine.deviceId(Network.pos(helper, hub.east().south()));
                    engine.approve(Network.pos(helper, hub), id);
                })
                .thenIdle(100)
                .thenExecute(() -> {
                    helper.assertTrue(!addressed(behindSwitch[0]), "the router has not let it in");
                    engine.approve(Network.pos(helper, router),
                            engine.deviceId(Network.pos(helper, hub.east().south())));
                })
                .thenWaitUntil(() -> helper.assertTrue(addressed(behindSwitch[0]), "approved, no address"))
                .thenExecute(() -> {
                    owner.leave();
                    engine.detachNic(9401, "eth0");
                    engine.detachNic(9402, "eth0");
                    engine.detachNic(9403, "eth0");
                    Network.clear(helper, router, router.east(), router.east(2), hub, hub.east(), hub.east().north(),
                            hub.east().south(), router.east().north());
                })
                .thenSucceed();
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 200)
    public void aSignalLampShowsTheLightOfItsDevice(GameTestHelper helper) {
        var owner = join(helper, "lock-lamp");
        Devices.place(helper, AT, ModContent.ROUTER, owner);
        // A router with nothing connected shows no light.
        helper.setBlock(AT.east(), ModContent.COPPER_CABLE);
        computer(helper, 9301, AT.east(2));
        helper.setBlock(AT.above(), ModContent.SIGNAL_LAMP);
        var pattern = DeviceStates.PATTERN;
        helper.startSequence()
                .thenWaitUntil(() -> {
                    SignalLampBlock.follow(helper.getLevel(), helper.absolutePos(AT));
                    var light = helper.getBlockState(AT).getValue(Lights.PROPERTY);
                    helper.assertTrue(helper.getBlockState(AT.above()).getValue(pattern)
                            == DeviceStates.Pattern.of(light) && light != Lights.OFF, "lamp differs from " + light);
                })
                .thenExecute(() -> helper.setBlock(AT, net.minecraft.world.level.block.Blocks.AIR))
                .thenExecute(() -> {
                    helper.assertTrue(helper.getBlockState(AT.above()).getValue(pattern) == DeviceStates.Pattern.OFF,
                            "still lit without a device");
                    owner.leave();
                    Network.engine(helper).detachNic(9301, "eth0");
                    Network.clear(helper, AT.above(), AT.east(), AT.east(2));
                })
                .thenSucceed();
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void aRelayGivesTheRedstoneItIsTold(GameTestHelper helper) {
        var owner = join(helper, "lock-relay");
        Devices.place(helper, AT, ModContent.NETWORK_RELAY, owner);
        var relay = (NetworkRelayBlockEntity) helper.getLevel().getBlockEntity(helper.absolutePos(AT));
        var pos = helper.absolutePos(AT);
        // The neighbour to the east asks westwards.
        relay.output(Direction.EAST, 11);
        helper.assertTrue(helper.getLevel().getSignal(pos, Direction.WEST) == 11, "no power to the east");
        helper.assertTrue(helper.getLevel().getSignal(pos, Direction.EAST) == 0, "power to the west");
        relay.output(Direction.EAST, 0);
        helper.assertTrue(helper.getLevel().getSignal(pos, Direction.WEST) == 0, "power stayed");
        owner.leave();
        Network.clear(helper, AT);
        helper.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 400)
    public void aCableTapCopiesUntilItIsStopped(GameTestHelper helper) {
        var owner = join(helper, "lock-tap");
        var router = new BlockPos(1, 2, 3);
        Devices.place(helper, router, ModContent.ROUTER, owner);
        for (int i = 1; i <= 3; i++) helper.setBlock(router.east(i), ModContent.COPPER_CABLE);
        var tapAt = router.east(2).south();
        Devices.place(helper, tapAt, ModContent.CABLE_TAP, owner);
        var first = computer(helper, 9201, router.east().north());
        var second = computer(helper, 9202, router.east(3).north());
        var tap = (CableTapBlockEntity) helper.getLevel().getBlockEntity(helper.absolutePos(tapAt));
        var copied = new long[1];
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(addressed(first) && addressed(second), "no addresses yet"))
                .thenExecute(() -> {
                    tap.start(CableTapBlockEntity.Filter.ALL);
                    first.ping(second.interfaces().getFirst().address().address(), 16);
                })
                .thenWaitUntil(() -> helper.assertTrue(tap.copied() > 0, "nothing copied"))
                .thenExecute(() -> {
                    helper.assertTrue(tap.read() != null, "nothing to read");
                    tap.stop();
                    copied[0] = tap.copied();
                    first.ping(second.interfaces().getFirst().address().address(), 16);
                })
                .thenIdle(40)
                .thenExecute(() -> {
                    helper.assertTrue(tap.copied() == copied[0] && tap.read() == null, "copied after stop");
                    owner.leave();
                    Network.engine(helper).detachNic(9201, "eth0");
                    Network.engine(helper).detachNic(9202, "eth0");
                    Network.clear(helper, router, router.east(), router.east(2), router.east(3), tapAt,
                            router.east().north(), router.east(3).north());
                })
                .thenSucceed();
    }
}
