package dev.trunkline.gametest;

import static dev.trunkline.gametest.GameTests.EMPTY_STRUCTURE;

import dev.trunkline.core.service.CustomerBook.Change;
import dev.trunkline.core.addr.Cidr;
import dev.trunkline.core.addr.DeviceId;
import dev.trunkline.core.addr.Ip4;
import dev.trunkline.core.engine.NetEngine;
import dev.trunkline.core.engine.NetLimits;
import dev.trunkline.core.firewall.Rule;
import dev.trunkline.core.host.HostStack;
import dev.trunkline.core.router.Router;
import dev.trunkline.mod.ModContent;
import dev.trunkline.mod.gui.screen.RecordCodec;
import dev.trunkline.mod.gui.screen.RouterView;
import dev.trunkline.mod.gui.screen.RouterView.RuleRow;
import dev.trunkline.mod.gui.screen.ScreenAction;
import dev.trunkline.mod.gui.screen.ScreenPackets;
import dev.trunkline.mod.gui.screen.ScreenView;
import dev.trunkline.mod.gui.screen.Screens;
import dev.trunkline.mod.gui.screen.SwitchView;
import dev.trunkline.mod.net.TreeNbt;
import io.netty.buffer.Unpooled;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestSequence;
import net.minecraft.network.FriendlyByteBuf;

/**
 * The router and switch screens on the server: every action is checked, and what it creates, changes, reorders
 * or removes has its effect on real traffic between two hosts on two sides of a router.
 */
public final class ScreenGameTests {
    private static final BlockPos ROUTER = new BlockPos(3, 2, 3);
    private static final BlockPos WEST_NIC = ROUTER.west(2);
    private static final BlockPos EAST_NIC = ROUTER.east(2);
    private static final int WEST = 4;
    private static final int EAST = 5;

    /** A router with one host on its west side and one on its east side, and its owner with the screen open. */
    private static final class Rig {
        final GameTestHelper helper;
        final Players.Recorder owner;
        final HostStack west;
        final HostStack east;
        private final int westId;
        private final int eastId;
        private final Map<String, String> pings = new HashMap<>();
        private int revision;

        Rig(GameTestHelper helper, int firstHost) {
            this.helper = helper;
            westId = firstHost;
            eastId = firstHost + 1;
            owner = Players.join(helper, "screen" + firstHost, ROUTER.south(2));
            Devices.place(helper, ROUTER, ModContent.ROUTER, owner);
            Devices.plainRouter(helper, ROUTER);
            helper.setBlock(ROUTER.west(), ModContent.COPPER_CABLE);
            helper.setBlock(ROUTER.east(), ModContent.COPPER_CABLE);
            helper.setBlock(WEST_NIC, ModContent.NETWORK_INTERFACE);
            helper.setBlock(EAST_NIC, ModContent.NETWORK_INTERFACE);
            west = host(westId, WEST_NIC);
            east = host(eastId, EAST_NIC);
            open();
        }

        private HostStack host(int id, BlockPos nic) {
            var engine = Network.engine(helper);
            engine.attachNic(id, "eth0", Network.pos(helper, nic));
            var host = engine.host(id);
            host.setListener((name, args) -> {
                if (name.equals("trunkline_ping")) {
                    pings.put(id + ":" + args[0], (boolean) args[1] ? "ok" : String.valueOf(args[2]));
                }
            });
            host.start();
            return host;
        }

        Router router() {
            return Network.engine(helper).router(Network.pos(helper, ROUTER));
        }

        Screens screens() {
            return Network.service(helper).screens();
        }

        ScreenView open() {
            var view = screens().open(owner, helper.absolutePos(ROUTER));
            helper.assertTrue(view != null, "no screen");
            revision = view.revision();
            return view;
        }

        /** An action as the open screen would send it: based on the revision it last saw. */
        Screens.Result act(ScreenAction action) {
            var result = screens().act(owner, helper.absolutePos(ROUTER), revision, action);
            var view = screens().current(owner);
            if (view != null) revision = view.revision();
            return result;
        }

        void done(ScreenAction action) {
            var result = act(action);
            helper.assertTrue(result.ok(), action + " was refused: " + result);
        }

        static Ip4 address(HostStack host) {
            var interfaces = host.interfaces();
            return interfaces.isEmpty() || interfaces.getFirst().address() == null ? null
                    : interfaces.getFirst().address().address();
        }

        DeviceId id(HostStack host) {
            return router().devices().stream().filter(d -> d.attached() && d.hostId() == host.id).findFirst()
                    .orElseThrow().id();
        }

        boolean addressed() {
            return address(west) != null && address(east) != null;
        }

        void clear() {
            var engine = Network.engine(helper);
            for (var host : List.of(west, east)) {
                host.stop();
                engine.detachNic(host.id, "eth0");
            }
            screens().close(owner);
            owner.leave();
            Network.clear(helper, ROUTER, ROUTER.west(), ROUTER.east(), WEST_NIC, EAST_NIC);
        }

        /** Adds steps which ping {@code to} from {@code from} and require the outcome {@code ok}. */
        GameTestSequence ping(GameTestSequence steps, String what, HostStack from, Supplier<Ip4> to, boolean ok) {
            var probe = new int[] { -1 };
            var refused = new boolean[1];
            return steps.thenExecuteAfter(2, () -> {
                probe[0] = -1;
                refused[0] = false;
                try {
                    probe[0] = from.ping(to.get(), 32);
                } catch (dev.trunkline.core.engine.NetException e) {
                    refused[0] = true;
                }
            }).thenWaitUntil(() -> helper.assertTrue(refused[0] || pings.containsKey(from.id + ":" + probe[0]),
                    what + ": no outcome yet")).thenExecute(() -> {
                        var outcome = refused[0] ? "refused" : pings.get(from.id + ":" + probe[0]);
                        helper.assertTrue("ok".equals(outcome) == ok, what + ": ping said " + outcome);
                    });
        }

        GameTestSequence start() {
            return helper.startSequence().thenWaitUntil(() -> helper.assertTrue(addressed(), "no addresses yet"));
        }
    }

    private static ScreenAction.SavePort port(int side, String name, boolean enabled, String address, String first,
            String last) {
        return new ScreenAction.SavePort(side, name, enabled, address.isEmpty(), address, true, first, last, List.of());
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 900)
    public void portSettingsAreSavedResetAndChangeWhatTrafficDoes(GameTestHelper helper) {
        var rig = new Rig(helper, 9100);
        var steps = rig.ping(rig.start(), "defaults", rig.west, () -> Rig.address(rig.east), true);
        steps = steps.thenExecute(() -> rig.done(port(WEST, "Workshop", true, "10.61.0.1/24", "10.61.0.50",
                "10.61.0.60")))
                .thenWaitUntil(() -> helper.assertTrue(Rig.address(rig.west) != null
                        && Rig.address(rig.west).toString().startsWith("10.61.0."), "still " + Rig.address(rig.west)))
                .thenExecute(() -> {
                    int low = Ip4.parse("10.61.0.50").value(), at = Rig.address(rig.west).value();
                    helper.assertTrue(at >= low && at <= low + 10, "outside the chosen range: " + Rig.address(rig.west));
                    helper.assertTrue(rig.router().portName(WEST).equals("Workshop"), "name");
                });
        steps = rig.ping(steps, "after the change", rig.west, () -> Rig.address(rig.east), true);
        steps = steps.thenExecute(() -> rig.done(port(WEST, "Workshop", false, "10.61.0.1/24", "", "")));
        steps = rig.ping(steps, "port switched off", rig.east, () -> Ip4.parse("10.61.0.1"), false);
        steps = steps.thenExecute(() -> rig.done(new ScreenAction.EnableAll()));
        steps = rig.ping(steps, "switched on again", rig.east, () -> Ip4.parse("10.61.0.1"), true);
        steps.thenExecute(() -> {
            rig.done(new ScreenAction.ResetPort(WEST));
            var config = rig.router().ports().get(WEST).config();
            helper.assertTrue(config.auto() && rig.router().portName(WEST).isEmpty(), "not reset: " + config);
            rig.clear();
        }).thenSucceed();
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 900)
    public void rulesAreCreatedEditedReorderedAndDeletedWithTheirEffect(GameTestHelper helper) {
        var rig = new Rig(helper, 9110);
        var block = new RuleRow[1];
        var allow = new RuleRow("allow", "", "", "", 0, 0);
        var steps = rig.ping(rig.start(), "no rules", rig.west, () -> Rig.address(rig.east), true);
        steps = steps.thenExecute(() -> {
            block[0] = new RuleRow("block", "", Rig.address(rig.west) + "/32", "", 0, 0);
            rig.done(new ScreenAction.AddRule(-1, block[0]));
        });
        steps = rig.ping(steps, "device blocked", rig.west, () -> Rig.address(rig.east), false);
        steps = steps.thenExecute(() -> rig.done(new ScreenAction.AddRule(-1, allow)));
        steps = rig.ping(steps, "the first rule wins", rig.west, () -> Rig.address(rig.east), false);
        steps = steps.thenExecute(() -> {
            rig.done(new ScreenAction.MoveRule(1, 0));
            helper.assertTrue(rig.router().firewall().getFirst().allow(), "not moved");
        });
        steps = rig.ping(steps, "allow moved first", rig.west, () -> Rig.address(rig.east), true);
        steps = steps.thenExecute(() -> rig.done(new ScreenAction.EditRule(0,
                new RuleRow("allow", "stream", "", "", 80, 80))));
        steps = rig.ping(steps, "allow narrowed to web", rig.west, () -> Rig.address(rig.east), false);
        steps = steps.thenExecute(() -> {
            rig.done(new ScreenAction.DeleteRule(1));
            rig.done(new ScreenAction.DeleteRule(0));
            helper.assertTrue(rig.router().firewall().isEmpty(), "rules left");
        });
        steps = rig.ping(steps, "rules deleted", rig.west, () -> Rig.address(rig.east), true);
        steps = steps.thenExecute(() -> {
            rig.done(new ScreenAction.WebOnly(Rig.address(rig.west) + "/32"));
            var rules = rig.router().firewall();
            var from = new Cidr(Rig.address(rig.west), 32);
            helper.assertTrue(rules.equals(List.of(new Rule(true, "stream", from, null, 80, 80),
                    new Rule(true, "datagram", from, null, 53, 53), new Rule(false, null, from, null, 0, 0))),
                    "web only: " + rules);
        });
        steps = rig.ping(steps, "web only stops ping", rig.west, () -> Rig.address(rig.east), false);
        steps.thenExecute(rig::clear).thenSucceed();
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 900)
    public void routesAreAddedEditedAndDeletedWithTheirEffect(GameTestHelper helper) {
        var rig = new Rig(helper, 9120);
        // A second router beside the first: the only next hop a route can name.
        helper.setBlock(ROUTER.north(), ModContent.COPPER_CABLE);
        Devices.place(helper, ROUTER.north(2), ModContent.ROUTER, rig.owner);
        Devices.plainRouter(helper, ROUTER.north(2));
        var only = new String[2];
        var steps = rig.ping(rig.start(), "no routes", rig.west, () -> Rig.address(rig.east), true)
                .thenWaitUntil(() -> helper.assertTrue(!rig.router().neighbours().isEmpty(), "no neighbour yet"));
        steps = steps.thenExecute(() -> {
            // A route just for the east host, handing its traffic to the neighbour, which only sends it back.
            only[0] = Rig.address(rig.east) + "/32";
            only[1] = rig.router().neighbours().getFirst().address().toString();
            rig.open();
            rig.done(new ScreenAction.SaveRoute("", only[0], only[1], 1));
        });
        steps = rig.ping(steps, "route through the neighbour", rig.west, () -> Rig.address(rig.east), false);
        steps = steps.thenExecute(() -> rig.done(new ScreenAction.SaveRoute(only[0], "172.29.0.0/16", only[1], 7)))
                .thenExecute(() -> helper.assertTrue(rig.router().routes().stream()
                        .anyMatch(r -> r.prefix().toString().equals("172.29.0.0/16") && r.metric() == 7)
                        && rig.router().routes().stream().noneMatch(r -> r.prefix().toString().equals(only[0])),
                        "not edited: " + rig.router().routes()));
        steps = rig.ping(steps, "route edited away", rig.west, () -> Rig.address(rig.east), true);
        steps = steps.thenExecute(() -> {
            rig.done(new ScreenAction.SaveRoute("172.29.0.0/16", only[0], only[1], 1));
        });
        steps = rig.ping(steps, "route back", rig.west, () -> Rig.address(rig.east), false);
        steps = steps.thenExecute(() -> rig.done(new ScreenAction.DeleteRoute(only[0])));
        steps = rig.ping(steps, "route deleted", rig.west, () -> Rig.address(rig.east), true);
        steps.thenExecute(() -> {
            rig.clear();
            Network.clear(helper, ROUTER.north(), ROUTER.north(2));
        }).thenSucceed();
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 900)
    public void devicesAreNamedReservedBlockedAndForgotten(GameTestHelper helper) {
        var rig = new Rig(helper, 9130);
        var wanted = new Ip4[1];
        var id = new DeviceId[1];
        var steps = rig.start().thenExecute(() -> {
            id[0] = rig.id(rig.west);
            wanted[0] = new Ip4((Rig.address(rig.west).value() & 0xFFFFFF00) + 77);
            rig.done(new ScreenAction.SaveDevice(id[0].toString(), "Till", wanted[0].toString()));
            var row = ((RouterView) rig.screens().current(rig.owner)).devices().stream()
                    .filter(d -> d.id().equals(id[0].toString())).findFirst().orElseThrow();
            helper.assertTrue(row.name().equals("Till") && row.reserved().equals(wanted[0].toString()), "row: " + row);
        }).thenWaitUntil(() -> helper.assertTrue(wanted[0].equals(Rig.address(rig.west)),
                "still " + Rig.address(rig.west)));
        steps = rig.ping(steps, "reserved", rig.east, () -> wanted[0], true);
        steps = steps.thenExecute(() -> rig.done(new ScreenAction.BlockDevice(id[0].toString(), true)));
        steps = rig.ping(steps, "blocked sending", rig.west, () -> Rig.address(rig.east), false);
        steps = rig.ping(steps, "blocked receiving", rig.east, () -> wanted[0], false);
        steps = steps.thenExecute(() -> rig.done(new ScreenAction.BlockDevice(id[0].toString(), false)));
        steps = rig.ping(steps, "unblocked", rig.west, () -> Rig.address(rig.east), true);
        steps.thenExecute(() -> {
            rig.done(new ScreenAction.BlockDevice(id[0].toString(), true));
            rig.done(new ScreenAction.ForgetDevice(id[0].toString()));
            helper.assertTrue(rig.router().records().isEmpty() && rig.router().barred().isEmpty(),
                    "something was kept");
            // Undo is one change, so name, reservation and block all come back.
            rig.done(new ScreenAction.RestoreDevice(id[0].toString(), "Till", wanted[0].toString(), true));
            helper.assertTrue("Till".equals(rig.router().record(id[0]).name())
                    && wanted[0].equals(rig.router().record(id[0]).address())
                    && rig.router().barred().contains(id[0]), "not restored");
            rig.done(new ScreenAction.ForgetDevice(id[0].toString()));
            // A device which has left is gone from the list once forgotten, and can still be brought back.
            var gone = DeviceId.parse("02:00:00:00:00:77");
            rig.done(new ScreenAction.RestoreDevice(gone.toString(), "Away", "", true));
            rig.done(new ScreenAction.ForgetDevice(gone.toString()));
            rig.done(new ScreenAction.RestoreDevice(gone.toString(), "Away", "", true));
            helper.assertTrue("Away".equals(rig.router().record(gone).name())
                    && rig.router().barred().contains(gone), "an absent device is not restored");
            rig.done(new ScreenAction.ForgetDevice(gone.toString()));
        });
        // Without its reservation the computer asks for an address again.
        steps = steps.thenIdle(40).thenWaitUntil(() -> helper.assertTrue(rig.addressed(), "no address after forgetting"));
        steps = rig.ping(steps, "forgotten", rig.west, () -> Rig.address(rig.east), true);
        steps.thenExecute(rig::clear).thenSucceed();
    }

    /** Everything an action could change. */
    private static String state(Rig rig) {
        var router = rig.router();
        return List.of(router.name(), router.ports().stream().map(p -> p.config() + router.portName(p.port())).toList(),
                router.firewall(), router.routes().stream().filter(r -> r.source().name().equals("STATIC")).toList(),
                // Not the counters: traffic moves those, and what is left of the data with them.
                router.records().stream().map(r -> List.of(r.device(), r.name(), String.valueOf(r.address()),
                        r.blocked(), r.service(), r.down(), r.up(), r.ends(), r.allow())).toList(),
                router.barred(), router.trusted(), router.rules(),
                Network.engine(rig.helper).hasDevicePassword(Network.pos(rig.helper, ROUTER)),
                Network.node(rig.helper, ROUTER).attributes(), router.forwards(),
                Network.engine(rig.helper).approval(Network.pos(rig.helper, ROUTER))).toString();
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 900)
    public void plansMadeOnTheScreenAreEnforcedAndSurviveARestart(GameTestHelper helper) {
        var rig = new Rig(helper, 9190);
        var steps = rig.ping(rig.start(), "open network", rig.west, () -> Rig.address(rig.east), true);
        steps = steps.thenExecute(() -> {
            rig.done(new ScreenAction.SetAccessRules(false, "https://isp.craft/buy", List.of()));
            var refused = rig.act(new ScreenAction.SetAccessRules(false, "http://isp.craft", List.of()));
            helper.assertTrue(!refused.ok(), "a portal without https was accepted");
            var view = (RouterView) rig.screens().current(rig.owner);
            helper.assertTrue(!view.access().open() && view.access().portal().equals("https://isp.craft/buy"),
                    "rules shown as " + view.access());
        });
        steps = rig.ping(steps, "closed, no plan", rig.west, () -> Rig.address(rig.east), false);
        steps = steps.thenWaitUntil(() -> helper.assertTrue(rig.west.interfaces().getFirst().restricted()
                && "https://isp.craft/buy".equals(rig.west.interfaces().getFirst().portal()), "no portal offered"))
                .thenExecute(() -> {
                    var west = rig.id(rig.west).toString();
                    var east = rig.id(rig.east).toString();
                    rig.done(new ScreenAction.SaveCustomer(west, "Day pass", 50_000, 1_000_000, 1440, true));
                    rig.done(new ScreenAction.SaveCustomer(east, "", 0, -1, 0, true));
                });
        steps = rig.ping(steps, "both have plans", rig.west, () -> Rig.address(rig.east), true);
        steps.thenExecute(() -> {
            var id = rig.id(rig.west);
            var view = (RouterView) rig.open();
            var row = view.customers().stream().filter(c -> c.id().equals(id.toString())).findFirst().orElseThrow();
            helper.assertTrue(row.service() && row.state().equals("active") && row.used() > 0
                    && row.bytes() < 1_000_000 && row.minutes() > 1430, "row: " + row);

            // A restart: what is written to the world file is read into a new network.
            var written = TreeNbt.write(Network.engine(helper).save());
            var loaded = NetEngine.load(new NetLimits(), 1, (host, name, args) -> {
            }, TreeNbt.read(written));
            var again = loaded.router(Network.pos(helper, ROUTER));
            helper.assertTrue(again.records().equals(rig.router().records())
                    && again.rules().equals(rig.router().rules()), "lost: " + again.records() + again.rules());
            restartedTraffic(helper, loaded, id);

            rig.done(new ScreenAction.SaveCustomer(id.toString(), row.given(), 0, 0, 0, false));
            helper.assertTrue(!rig.router().record(id).service(), "the service was not taken away");
            rig.done(new ScreenAction.RestoreCustomer(id.toString(), row.given(), row.down(), row.up(), row.bytes(),
                    row.minutes()));
            helper.assertTrue(rig.router().record(id).bytes() == row.bytes(), "undo");
            rig.done(new ScreenAction.SaveCustomer(id.toString(), row.given(), 0, 0, 0, false));
            rig.done(new ScreenAction.SetAccessRules(true, "", List.of()));
            rig.clear();
        }).thenSucceed();
    }

    /** The loaded network lets the device with service through and, without it, refuses. */
    private static void restartedTraffic(GameTestHelper helper, NetEngine loaded, DeviceId device) {
        var west = Network.pos(helper, WEST_NIC);
        var east = Network.pos(helper, EAST_NIC);
        var outcomes = new ArrayList<String>();
        var tick = new long[1];
        loaded.attachNic(1, "eth0", west);
        loaded.attachNic(2, "eth0", east);
        var from = loaded.host(1);
        var to = loaded.host(2);
        from.setListener((name, args) -> {
            if (name.equals("trunkline_ping")) outcomes.add((boolean) args[1] ? "ok" : String.valueOf(args[2]));
        });
        from.start();
        to.start();
        for (int i = 0; i < 200 && (Rig.address(from) == null || Rig.address(to) == null); i++) loaded.tick(++tick[0]);
        for (boolean planned : new boolean[] { true, false }) {
            if (!planned) loaded.router(Network.pos(helper, ROUTER)).change(device, new Change().noService());
            int before = outcomes.size();
            from.ping(Rig.address(to), 32);
            for (int i = 0; i < 200 && outcomes.size() == before; i++) loaded.tick(++tick[0]);
            var expected = planned ? "ok" : "restricted";
            helper.assertTrue(outcomes.size() > before && outcomes.getLast().equals(expected),
                    "after the restart, wanted " + expected + ": " + outcomes);
        }
    }

    /** One well formed action of every kind. */
    private static List<ScreenAction> everyAction(String device) {
        var rule = new RuleRow("block", "", "", "", 0, 0);
        return List.of(new ScreenAction.SetName("Mine now"), port(WEST, "x", false, "", "", ""),
                new ScreenAction.ResetPort(WEST), new ScreenAction.EnableAll(), new ScreenAction.EditRule(0, rule),
                new ScreenAction.AddRule(-1, rule), new ScreenAction.DeleteRule(0), new ScreenAction.MoveRule(0, 1),
                new ScreenAction.WebOnly(""), new ScreenAction.SaveRoute("", "172.30.0.0/16", "10.0.0.9", 1),
                new ScreenAction.DeleteRoute("172.31.0.0/16"), new ScreenAction.SaveDevice(device, "x", ""),
                new ScreenAction.BlockDevice(device, true), new ScreenAction.ForgetDevice(device),
                new ScreenAction.Trust("02:00:00:00:00:01", true), new ScreenAction.SetPassword("stolen"),
                new ScreenAction.RestoreDevice(device, "x", "", true),
                new ScreenAction.Wireless(new dev.trunkline.mod.gui.screen.WirelessAction.Unpair()),
                new ScreenAction.SaveCustomer(device, "x", 2000, 1000, 60, true),
                new ScreenAction.RestoreCustomer(device, "x", 0, 0, -1, 0),
                new ScreenAction.SetAccessRules(false, "https://isp.craft/buy", List.of("10.0.0.9")),
                new ScreenAction.SetSuggestions("http://isp.craft", "", ""),
                new ScreenAction.OfferTransit("02:00:00:00:00:01", 2000, 1000),
                new ScreenAction.ChangeTransit("02:00:00:00:00:01", ScreenAction.TransitStep.REMOVE),
                new ScreenAction.SetTransitPolicy(true), new ScreenAction.SetAccess(true),
                new ScreenAction.SetLease("02:00:00:00:00:01", 2000, 1000),
                new ScreenAction.ChangeLease("02:00:00:00:00:01", ScreenAction.LeaseStep.REMOVE),
                new ScreenAction.SetRole("home", -1), new ScreenAction.AddForward("stream", 80, 80, "10.0.0.9", 80, "x"),
                new ScreenAction.RemoveForward("stream", 80), new ScreenAction.SetProvider("64512"),
                new ScreenAction.Answer(1, true), new ScreenAction.RemoveComputer(1),
                new ScreenAction.TapStart("", "", 0), new ScreenAction.TapStop(), new ScreenAction.RelayShowKey(),
                new ScreenAction.RelayHideKey(), new ScreenAction.RelayNewKey(), new ScreenAction.RelayAttached(true),
                new ScreenAction.RelayOutput(0, 15), new ScreenAction.SetApproval(true),
                new ScreenAction.ApproveDevice(device), new ScreenAction.RefuseDevice(device),
                new ScreenAction.SetManaged(true, "guest"), new ScreenAction.SetHomePassword("guest"),
                new ScreenAction.LockNow());
    }

    /**
     * "Lock now" only forgets what the sender typed himself, so anyone looking at a device may send it, also from an
     * old view; every other action needs the right to manage and the latest view.
     */
    private static void refusedOrOwnLock(GameTestHelper helper, Screens.Result result, String key,
            ScreenAction action) {
        if (action instanceof ScreenAction.LockNow) {
            helper.assertTrue(result.ok(), "lock now: " + result);
        } else {
            refused(helper, result, key, action);
        }
    }

    private static void refused(GameTestHelper helper, Screens.Result result, String key, ScreenAction action) {
        helper.assertTrue(!result.ok() && result.key().equals("gui.trunkline.error." + key),
                action + " should be refused as " + key + ": " + result);
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 600)
    public void everyActionIsRefusedForOthersFromAfarAndWhenStale(GameTestHelper helper) {
        var rig = new Rig(helper, 9140);
        var other = Players.join(helper, "intruder", ROUTER.south(2));
        var later = rig.start().thenExecute(() -> {
            var device = rig.id(rig.west).toString();
            rig.done(new ScreenAction.AddRule(-1, new RuleRow("allow", "", "", "", 0, 0)));
            rig.done(new ScreenAction.AddRule(-1, new RuleRow("block", "", "", "", 9, 9)));
            rig.done(new ScreenAction.SaveRoute("", "172.31.0.0/16", "10.0.0.9", 1));
            var actions = everyAction(device);
            helper.assertTrue(actions.size() == ScreenAction.class.getPermittedSubclasses().length - 1,
                    "an action is missing from this test");
            var at = helper.absolutePos(ROUTER);
            var before = state(rig);
            int revision = rig.router().revision();

            // Without a screen, and with the read-only screen another player gets.
            for (var action : actions) {
                refused(helper, rig.screens().act(other, at, revision, action), "no_screen", action);
            }
            var view = (RouterView) rig.screens().open(other, at);
            helper.assertTrue(!view.manage() && view.devices().isEmpty() && view.rules().isEmpty()
                    && view.routes().isEmpty() && view.deviceId().isEmpty()
                    && view.ports().stream().allMatch(p -> p.address().isEmpty()), "the read-only view tells too much");
            for (var action : actions) {
                refusedOrOwnLock(helper, rig.screens().act(other, at, view.revision(), action), "denied", action);
                // Stay under the rate limit: every check counts.
                rig.screens().open(other, at);
            }
            helper.assertTrue(state(rig).equals(before), "another player changed something: " + state(rig));

            // Stale: based on what the router was before the latest change.
            for (var action : actions) {
                rig.screens().open(rig.owner, at);
                refusedOrOwnLock(helper, rig.screens().act(rig.owner, at, revision - 1, action), "stale", action);
            }
            helper.assertTrue(state(rig).equals(before), "a stale action changed something");

            // From too far away: refused, and the session ends.
            for (var action : actions) {
                rig.owner.standAt(helper, ROUTER.south(2));
                rig.screens().open(rig.owner, at);
                rig.owner.standAt(helper, ROUTER.south(40));
                refused(helper, rig.screens().act(rig.owner, at, revision, action), "out_of_reach", action);
                refused(helper, rig.screens().act(rig.owner, at, revision, action), "no_screen", action);
            }
            helper.assertTrue(state(rig).equals(before), "an action from afar changed something");
            rig.owner.standAt(helper, ROUTER.south(2));

            // A late goodbye of another screen does not end this one; its own does.
            rig.open();
            rig.screens().act(rig.owner, at.above(), 0, new ScreenAction.Close());
            helper.assertTrue(rig.screens().current(rig.owner) != null, "closed by another screen's goodbye");
            rig.screens().act(rig.owner, at, 0, new ScreenAction.Close());
            helper.assertTrue(rig.screens().current(rig.owner) == null, "not closed");

            rig.open();
            boolean limited = false;
            for (int i = 0; i < 40; i++) {
                limited |= rig.act(new ScreenAction.EnableAll()).key().equals("gui.trunkline.error.too_fast");
            }
            helper.assertTrue(limited, "actions are not rate limited");
        });
        later.thenExecute(() -> {
            other.leave();
            rig.clear();
        }).thenSucceed();
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 600)
    public void malformedAndOversizedActionsChangeNothing(GameTestHelper helper) {
        var rig = new Rig(helper, 9150);
        rig.start().thenExecute(() -> {
            var device = rig.id(rig.west).toString();
            var unknown = "02:00:00:00:00:77";
            var long33 = "x".repeat(33);
            var web = new RuleRow("block", "", "", "", 80, 80);
            var bad = new ArrayList<ScreenAction>(List.of(
                    new ScreenAction.SetName(long33), new ScreenAction.SetName("a\nb"),
                    new ScreenAction.SetName("\u00A7kmagic"),
                    port(6, "", true, "", "", ""), port(-1, "", true, "", "", ""), port(WEST, long33, true, "", "", ""),
                    port(WEST, "", true, "not an address", "", ""), port(WEST, "", true, "10.1.0.1/33", "", ""),
                    port(WEST, "", true, "10.1.0.1/24", "10.1.0.5", ""),
                    port(WEST, "", true, "10.1.0.1/24", "10.2.0.5", "10.2.0.9"),
                    port(WEST, "", true, "10.1.0.1/24", "10.1.0.9", "10.1.0.5"),
                    new ScreenAction.SavePort(WEST, "", true, true, "", true, "", "", List.of("dns")),
                    new ScreenAction.SavePort(WEST, "", true, true, "", true, "", "",
                            List.of("1.1.1.1", "1.1.1.2", "1.1.1.3", "1.1.1.4", "1.1.1.5")),
                    new ScreenAction.ResetPort(6), new ScreenAction.EditRule(0, web),
                    new ScreenAction.AddRule(-1, new RuleRow("", "", "", "", 0, 0)),
                    new ScreenAction.AddRule(-1, new RuleRow("block", "", "abc", "", 0, 0)),
                    new ScreenAction.AddRule(-1, new RuleRow("block", "carrier", "", "", 0, 0)),
                    new ScreenAction.AddRule(-1, new RuleRow("block", "", "", "", 90, 80)),
                    new ScreenAction.AddRule(-1, new RuleRow("block", "", "", "", 1, 70_000)),
                    new ScreenAction.DeleteRule(0), new ScreenAction.DeleteRule(-1), new ScreenAction.MoveRule(0, 9),
                    new ScreenAction.WebOnly("zz"), new ScreenAction.SaveRoute("", "nonsense", "10.0.0.1", 1),
                    new ScreenAction.SaveRoute("", "172.30.0.0/16", "x", 1),
                    new ScreenAction.SaveRoute("", "172.30.0.0/16", "10.0.0.1", -1),
                    new ScreenAction.SaveRoute("172.28.0.0/16", "172.30.0.0/16", "10.0.0.1", 1),
                    new ScreenAction.DeleteRoute("zz"),
                    new ScreenAction.SaveDevice("junk", "a", ""), new ScreenAction.SaveDevice(unknown, "a", ""),
                    new ScreenAction.SaveDevice(device, long33, ""),
                    new ScreenAction.SaveDevice(device, "a", "not an address"),
                    new ScreenAction.SaveDevice(device, "a", "192.168.77.7"),
                    new ScreenAction.BlockDevice(unknown, true), new ScreenAction.ForgetDevice(unknown),
                    new ScreenAction.Trust("junk", true), new ScreenAction.SetPassword("p".repeat(200))));
            var before = state(rig);
            for (var action : bad) {
                rig.open();
                var result = rig.act(action);
                helper.assertTrue(!result.ok(), "accepted: " + action);
                helper.assertTrue(state(rig).equals(before), action + " changed something: " + state(rig));
            }

            // Too long for the packet: a client cannot even deliver it.
            var lenient = RecordCodec.of(ScreenAction.class, 10_000, 100);
            var at = helper.absolutePos(ROUTER);
            for (ScreenAction action : List.of(new ScreenAction.SetName("x".repeat(ScreenPackets.MAX_STRING + 1)),
                    new ScreenAction.SavePort(WEST, "", true, true, "", true, "", "",
                            java.util.Collections.nCopies(ScreenPackets.MAX_LIST + 1, "1.1.1.1")),
                    new ScreenAction.SetName("x".repeat(ScreenPackets.MAX_BYTES + 1)))) {
                var buffer = new FriendlyByteBuf(Unpooled.buffer());
                buffer.writeBlockPos(at);
                buffer.writeVarInt(0);
                lenient.encode(buffer, action);
                boolean rejected = false;
                try {
                    ScreenPackets.Act.CODEC.decode(buffer);
                } catch (io.netty.handler.codec.DecoderException e) {
                    rejected = true;
                }
                helper.assertTrue(rejected, "an oversized packet was read: " + action.getClass().getSimpleName());
            }

            // And every well formed one arrives as it was sent.
            for (var action : everyAction(device)) {
                var buffer = new FriendlyByteBuf(Unpooled.buffer());
                ScreenPackets.Act.CODEC.encode(buffer, new ScreenPackets.Act(at, 7, action));
                var read = ScreenPackets.Act.CODEC.decode(buffer);
                helper.assertTrue(read.action().equals(action) && read.revision() == 7 && read.pos().equals(at),
                        "read back as " + read);
            }
            rig.clear();
        }).thenSucceed();
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void theSwitchScreenServesItsOwnerAndOnlyShowsOthers(GameTestHelper helper) {
        var pos = new BlockPos(3, 2, 3);
        var owner = Players.join(helper, "switcher", pos.south(2));
        var other = Players.join(helper, "visitor", pos.south(2));
        var screens = Network.service(helper).screens();
        var at = helper.absolutePos(pos);
        try {
            Devices.place(helper, pos, ModContent.NETWORK_SWITCH, owner);
            helper.setBlock(pos.east(), ModContent.COPPER_CABLE);
            var view = (SwitchView) screens.open(owner, at);
            helper.assertTrue(view.manage() && view.links().size() == 6
                    && view.links().stream().filter(l -> l.attached().name().equals("CABLE")).count() == 1, "" + view);
            var result = screens.act(owner, at, view.revision(), new ScreenAction.SetName("Hall"));
            helper.assertTrue(result.ok(), "name: " + result);
            helper.assertTrue("Hall".equals(Network.node(helper, pos).attribute("name")), "not named");
            refused(helper, screens.act(owner, at, view.revision(), new ScreenAction.SetName("Old")), "stale",
                    new ScreenAction.SetName("Old"));
            var current = screens.current(owner).revision();
            // Without a password somebody else looks, and only looks.
            var theirs = (SwitchView) screens.open(other, at);
            helper.assertTrue(!theirs.manage() && theirs.devices().isEmpty() && theirs.deviceId().isEmpty()
                    && !theirs.passwordSet(), "the read-only view tells too much: " + theirs);
            refused(helper, screens.act(other, at, theirs.revision(), new ScreenAction.SetName("Theirs")), "denied",
                    new ScreenAction.SetName("Theirs"));
            helper.assertTrue(!screens.act(owner, at, current, new ScreenAction.SetName("x".repeat(33))).ok(), "long");
            helper.assertTrue(!screens.act(owner, at, current, new ScreenAction.EnableAll()).ok(), "router action");
            helper.assertTrue(screens.act(owner, at, current, new ScreenAction.SetPassword("hunter22")).ok(), "set");
            helper.assertTrue(Network.engine(helper).unlockDevice(9160, Network.pos(helper, pos),
                    "hunter22".getBytes(StandardCharsets.UTF_8)), "the password does not unlock");

            // With one, the screen they had open becomes the locked one at their next click, and none opens.
            for (var action : List.of(new ScreenAction.SetName("Theirs"), new ScreenAction.SetPassword(""))) {
                screens.act(other, at, theirs.revision(), action);
                helper.assertTrue(screens.current(other) == null && screens.open(other, at) == null,
                        "a locked switch still shows itself after " + action);
            }
            helper.assertTrue("Hall".equals(Network.node(helper, pos).attribute("name"))
                    && Network.engine(helper).hasDevicePassword(Network.pos(helper, pos)), "changed by a visitor");

            owner.standAt(helper, pos.south(40));
            refused(helper, screens.act(owner, at, current, new ScreenAction.SetName("Far")), "out_of_reach",
                    new ScreenAction.SetName("Far"));
        } finally {
            screens.close(other);
            owner.leave();
            other.leave();
        }
        Network.clear(helper, pos, pos.east());
        helper.succeed();
    }
}
