package dev.trunkline.gametest;

import static dev.trunkline.gametest.GameTests.EMPTY_STRUCTURE;

import dev.trunkline.core.engine.BackboneBudget;
import dev.trunkline.core.addr.DeviceId;
import dev.trunkline.mod.ModContent;
import dev.trunkline.mod.gui.screen.BackboneView;
import dev.trunkline.mod.gui.screen.NicView;
import dev.trunkline.mod.gui.screen.RadioView;
import dev.trunkline.mod.gui.screen.ScreenAction;
import dev.trunkline.mod.gui.screen.ScreenView;
import dev.trunkline.mod.gui.screen.WirelessAction;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;

/** Every action of the access point, tower, backbone and interface screens is checked on the server. */
public final class WirelessScreenGameTests {
    private static ScreenView open(GameTestHelper helper, ServerPlayer player, BlockPos pos) {
        var view = Network.service(helper).screens().open(player, helper.absolutePos(pos));
        helper.assertTrue(view != null, "no screen");
        return view;
    }

    private static ScreenView current(GameTestHelper helper, ServerPlayer player) {
        return Network.service(helper).screens().current(player);
    }

    /** The action's outcome key, based on what the player sees now. */
    private static String act(GameTestHelper helper, ServerPlayer player, BlockPos pos, ScreenAction action) {
        return Network.service(helper).screens()
                .act(player, helper.absolutePos(pos), current(helper, player).revision(), action).key();
    }

    private static String wireless(GameTestHelper helper, ServerPlayer player, BlockPos pos, WirelessAction action) {
        return act(helper, player, pos, new ScreenAction.Wireless(action));
    }

    private static void expect(GameTestHelper helper, String got, String wanted) {
        helper.assertTrue(got.equals("gui.trunkline." + wanted), "expected " + wanted + ", got " + got);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void accessPointActionsAreChecked(GameTestHelper helper) {
        var pos = new BlockPos(2, 2, 2);
        var owner = Players.join(helper, "wlowner", new BlockPos(2, 2, 4));
        var other = Players.join(helper, "wlother", new BlockPos(3, 2, 4));
        try {
            Devices.place(helper, pos, ModContent.ACCESS_POINT, owner);
            var engine = Network.engine(helper);
            var node = Network.pos(helper, pos);
            var view = (RadioView) open(helper, owner, pos);
            helper.assertTrue(view.manage() && !view.secured() && view.name().startsWith("net-"), "defaults " + view);

            expect(helper, act(helper, owner, pos, new ScreenAction.SetName("")), "error.name_empty");
            expect(helper, act(helper, owner, pos, new ScreenAction.SetName("x".repeat(33))), "error.detail");
            expect(helper, act(helper, owner, pos, new ScreenAction.SetName("a\u00a7b")), "error.detail");
            expect(helper, act(helper, owner, pos, new ScreenAction.SetName("Lab")), "toast.saved");
            expect(helper, wireless(helper, owner, pos, new WirelessAction.SetSecurity(false, "")), "error.key");
            expect(helper, wireless(helper, owner, pos, new WirelessAction.SetSecurity(false, "k".repeat(65))),
                    "error.key");
            expect(helper, wireless(helper, owner, pos, new WirelessAction.SetSecurity(false, "correct horse")),
                    "toast.password_set");
            helper.assertTrue(engine.node(node).attribute("key").equals("correct horse")
                    && engine.node(node).attribute("ssid").equals("Lab"), "not applied");
            helper.assertTrue(((RadioView) current(helper, owner)).secured()
                    && !current(helper, owner).toString().contains("correct horse"), "the password was sent");
            expect(helper, wireless(helper, owner, pos, new WirelessAction.SetCarrier("not a domain!")),
                    "error.carrier");
            expect(helper, wireless(helper, owner, pos, new WirelessAction.SetCarrier("tel.craft")), "toast.saved");
            helper.assertTrue(engine.node(node).attribute("carrier").equals("tel.craft"), "no carrier");
            expect(helper, wireless(helper, owner, pos, new WirelessAction.SetCarrier("")), "toast.saved");
            expect(helper, wireless(helper, owner, pos, new WirelessAction.SetSecurity(true, "")),
                    "toast.password_removed");

            // A wireless computer: block, gone, listed, unblock, back.
            var device = engine.newDeviceId();
            engine.attachWireless(9101, "wlan0", device, node);
            engine.configureWireless(9101, "wlan0", "Lab", "");
            helper.assertTrue(engine.clients(node).size() == 1, "not associated");
            expect(helper, wireless(helper, owner, pos, new WirelessAction.Block(new DeviceId(1).toString())),
                    "error.not_connected");
            expect(helper, wireless(helper, owner, pos, new WirelessAction.Block("zz")), "error.invalid");
            open(helper, owner, pos);
            expect(helper, wireless(helper, owner, pos, new WirelessAction.Unblock(device.toString())),
                    "error.not_blocked");
            expect(helper, wireless(helper, owner, pos, new WirelessAction.Block(device.toString())), "toast.blocked");
            var after = (RadioView) current(helper, owner);
            helper.assertTrue(after.blocked().size() == 1 && after.clients().isEmpty()
                    && engine.clients(node).isEmpty(), "block had no effect " + after);
            expect(helper, wireless(helper, owner, pos, new WirelessAction.Unblock(device.toString())),
                    "toast.unblocked");
            helper.assertTrue(engine.clients(node).size() == 1, "not back after unblock");
            engine.detachNic(9101, "wlan0");

            // Stale, too far, not the owner, and another kind of screen's action.
            int old = current(helper, owner).revision();
            Network.service(helper).changeSettings(node, java.util.Map.of("ssid", "Changed"));
            expect(helper, Network.service(helper).screens().act(owner, helper.absolutePos(pos), old,
                    new ScreenAction.SetName("Lost")).key(), "error.stale");
            expect(helper, wireless(helper, owner, pos, new WirelessAction.Unpair()), "error.invalid");
            var seen = (RadioView) open(helper, other, pos);
            helper.assertTrue(!seen.manage() && seen.clients().isEmpty() && seen.blocked().isEmpty()
                    && seen.deviceId().isEmpty(), "a stranger sees too much " + seen);
            expect(helper, act(helper, other, pos, new ScreenAction.SetName("Mine")), "error.denied");
            owner.standAt(helper, pos.offset(30, 0, 0));
            expect(helper, act(helper, owner, pos, new ScreenAction.SetName("Far")), "error.out_of_reach");
            helper.assertTrue(engine.node(node).attribute("ssid").equals("Changed"), "a refused change happened");
        } finally {
            owner.leave();
            other.leave();
            Network.clear(helper, pos);
        }
        helper.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void towersListTheirNeighboursAndChannels(GameTestHelper helper) {
        var first = new BlockPos(1, 2, 2);
        var second = new BlockPos(5, 2, 2);
        var third = new BlockPos(5, 2, 6);
        var owner = Players.join(helper, "towerowner", new BlockPos(1, 2, 4));
        var other = Players.join(helper, "towerother", new BlockPos(5, 2, 4));
        try {
            Devices.place(helper, first, ModContent.RADIO_TOWER, owner);
            Devices.place(helper, second, ModContent.RADIO_TOWER, owner);
            Devices.place(helper, third, ModContent.RADIO_TOWER, other);
            for (var tower : new BlockPos[] { first, second }) {
                Network.service(helper).changeSettings(Network.pos(helper, tower), java.util.Map.of("channel", "valley"));
            }
            var view = (RadioView) open(helper, owner, first);
            helper.assertTrue(view.tower() && view.linked().size() == 1 && view.linked().getFirst().distance() == 4
                    && view.linked().getFirst().direction().equals("east"), "links " + view.linked());
            helper.assertTrue(view.nearby().stream().anyMatch(n -> !n.yours()), "no foreign channel " + view.nearby());
            expect(helper, act(helper, owner, first, new ScreenAction.SetName("ridge")), "toast.saved");
            view = (RadioView) current(helper, owner);
            helper.assertTrue(view.linked().isEmpty() && view.name().equals("ridge"), "still linked " + view);
        } finally {
            owner.leave();
            other.leave();
            Network.clear(helper, first, second, third);
        }
        helper.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void backbonePairingIsChecked(GameTestHelper helper) {
        var first = new BlockPos(2, 2, 2);
        var second = new BlockPos(2, 2, 6);
        var foreign = new BlockPos(6, 2, 2);
        var owner = Players.join(helper, "bbowner", new BlockPos(2, 2, 4));
        var other = Players.join(helper, "bbother", new BlockPos(3, 2, 4));
        try {
            Devices.place(helper, first, ModContent.BACKBONE_TERMINAL, owner);
            Devices.place(helper, second, ModContent.BACKBONE_TERMINAL, owner);
            Devices.place(helper, foreign, ModContent.BACKBONE_TERMINAL, other);
            var mine = Network.pos(helper, second).toString();
            var view = (BackboneView) open(helper, owner, first);
            helper.assertTrue(view.enabled() && !view.paired()
                    && view.others().stream().anyMatch(o -> o.key().equals(mine)), "others " + view);
            expect(helper, wireless(helper, owner, first, new WirelessAction.Unpair()), "error.not_paired");
            expect(helper, wireless(helper, owner, first,
                    new WirelessAction.Pair(Network.pos(helper, foreign).toString())), "error.detail");
            expect(helper, wireless(helper, owner, first,
                    new WirelessAction.Pair(Network.pos(helper, first).toString())), "error.detail");
            expect(helper, wireless(helper, owner, first, new WirelessAction.Pair("nonsense")), "error.invalid");
            // A new world's backbone links dimensions only; these two stand in one, as in an old world.
            var budget = Network.engine(helper).backboneBudget();
            var mode = budget.mode();
            budget.mode(BackboneBudget.Mode.LIMITED);
            expect(helper, wireless(helper, owner, first, new WirelessAction.Pair(mine)), "error.detail");
            budget.mode(BackboneBudget.Mode.UNLIMITED);
            expect(helper, wireless(helper, owner, first, new WirelessAction.Pair(mine)), "toast.paired");
            view = (BackboneView) current(helper, owner);
            helper.assertTrue(view.paired() && view.partnerPresent()
                    && view.partner().equals(helper.absolutePos(second)), "not paired " + view);
            var stranger = (BackboneView) open(helper, other, first);
            helper.assertTrue(!stranger.manage() && stranger.others().isEmpty()
                    && stranger.partnerDimension().isEmpty(), "a stranger sees the partner " + stranger);
            expect(helper, wireless(helper, other, first, new WirelessAction.Unpair()), "error.denied");
            open(helper, owner, first);
            expect(helper, wireless(helper, owner, first, new WirelessAction.Unpair()), "toast.unpaired");
            helper.assertTrue(Network.node(helper, second).attribute("pair").isEmpty(), "partner kept the link");
            budget.mode(mode);
        } finally {
            owner.leave();
            other.leave();
            Network.clear(helper, first, second, foreign);
        }
        helper.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = LuaPacing.TIMEOUT_TICKS)
    public void interfaceAddressesAreChecked(GameTestHelper helper) {
        var computer = new BlockPos(1, 2, 2);
        var nic = new BlockPos(2, 2, 2);
        var owner = Players.join(helper, "nicowner", new BlockPos(2, 2, 4));
        Devices.place(helper, nic, ModContent.NETWORK_INTERFACE, owner);
        var view = (NicView) open(helper, owner, nic);
        helper.assertTrue(view.computer() < 0 && !view.health().problems().isEmpty(), "no problem card " + view);
        expect(helper, wireless(helper, owner, nic, new WirelessAction.SetAddress(true, "10.9.0.2/24", "", "")),
                "error.no_computer");
        TestComputers.boot(helper, computer, "while true do sleep(1) end");
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(Network.service(helper).nics()
                        .bound(Network.pos(helper, nic)) != null, "not bound"))
                .thenExecute(() -> {
                    open(helper, owner, nic);
                    for (var bad : new String[][] { { "10.9.0.2", "", "" }, { "10.9.0.2/31", "", "" },
                            { "10.9.0.0/24", "", "" }, { "10.9.0.2/24", "10.8.0.1", "" },
                            { "10.9.0.2/24", "", "1.2.3.4,1.2.3.5,1.2.3.6,1.2.3.7,1.2.3.8" },
                            { "10.9.0.2/24", "", "dns" } }) {
                        var key = wireless(helper, owner, nic,
                                new WirelessAction.SetAddress(true, bad[0], bad[1], bad[2]));
                        helper.assertTrue(key.startsWith("gui.trunkline.error."), bad[0] + bad[1] + bad[2] + ": " + key);
                    }
                    expect(helper, wireless(helper, owner, nic,
                            new WirelessAction.SetAddress(true, "10.9.0.2/24", "10.9.0.1", "10.9.0.3")),
                            "toast.saved");
                    var now = (NicView) current(helper, owner);
                    helper.assertTrue(now.manual() && now.address().equals("10.9.0.2/24")
                            && now.router().equals("10.9.0.1") && now.dns().size() == 1, "not set " + now);
                    expect(helper, wireless(helper, owner, nic, new WirelessAction.SetAddress(false, "", "", "")),
                            "toast.saved");
                    helper.assertTrue(!((NicView) current(helper, owner)).manual(), "still manual");
                    owner.leave();
                    Network.clear(helper, computer, nic);
                })
                .thenSucceed();
    }
}
