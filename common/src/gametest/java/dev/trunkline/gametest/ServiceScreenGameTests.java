package dev.trunkline.gametest;

import static dev.trunkline.gametest.GameTests.EMPTY_STRUCTURE;

import dev.trunkline.core.json.Json;
import dev.trunkline.core.registry.RootRegistry;
import dev.trunkline.core.security.Crypto;
import dev.trunkline.mod.ModContent;
import dev.trunkline.mod.gui.services.ServiceAction;
import dev.trunkline.mod.gui.services.ServicePackets;
import dev.trunkline.mod.gui.services.ServiceScreens;
import dev.trunkline.mod.gui.services.ServiceView;
import io.netty.buffer.Unpooled;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.FriendlyByteBuf;

/** The server side of the registry, rack and analyzer screens: every action is checked, nothing extra is told. */
public final class ServiceScreenGameTests {
    private static ServiceScreens screens(GameTestHelper helper) {
        return ServiceScreens.of(Network.service(helper));
    }

    private static ServiceScreens.Result act(GameTestHelper helper, Players.Recorder player, BlockPos pos,
            ServiceAction action) {
        var view = screens(helper).current(player);
        return screens(helper).act(player, helper.absolutePos(pos), view == null ? 0 : view.revision(), action);
    }

    private static void refused(GameTestHelper helper, ServiceScreens.Result result, String why) {
        helper.assertTrue(!result.ok() && result.key().equals("gui.trunkline.error." + why),
                "expected refusal '" + why + "', got " + result);
    }

    private static void register(GameTestHelper helper, String name, String playerId) {
        var engine = Network.engine(helper);
        var keys = Crypto.ed25519KeyPair();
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

    private static void roundTrip(GameTestHelper helper, ServiceView view) {
        var buf = new FriendlyByteBuf(Unpooled.buffer());
        var state = new ServicePackets.State(true, view);
        var type = ServicePackets.State.class;
        try {
            var field = type.getDeclaredField("CODEC");
            field.setAccessible(true);
            @SuppressWarnings("unchecked")
            var codec = (net.minecraft.network.codec.StreamCodec<FriendlyByteBuf, ServicePackets.State>) field.get(null);
            codec.encode(buf, state);
            helper.assertTrue(codec.decode(buf).equals(state), "the view changed on the wire: " + view);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void registryScreenChecksEveryAction(GameTestHelper helper) {
        var pos = new BlockPos(2, 2, 2);
        var owner = Players.join(helper, "regowner", new BlockPos(2, 2, 4));
        var other = Players.join(helper, "regother", new BlockPos(3, 2, 4));
        var op = Players.join(helper, "regop", new BlockPos(1, 2, 4));
        var server = helper.getLevel().getServer();
        // The test server's own operator level is 0, so the level is given outright.
        server.getPlayerList().getOps().add(new net.minecraft.server.players.ServerOpListEntry(op.getGameProfile(), 2,
                false));
        var engine = Network.engine(helper);
        try {
            Devices.place(helper, pos, ModContent.REGISTRY_NODE, owner);
            register(helper, "screen-mine.craft", owner.getUUID().toString());
            register(helper, "screen-theirs.craft", other.getUUID().toString());

            refused(helper, act(helper, owner, pos, new ServiceAction.Search("x")), "no_screen");

            var view = (ServiceView.Registry) screens(helper).open(owner, helper.absolutePos(pos));
            roundTrip(helper, view);
            helper.assertTrue(view.manage() && !view.operator(), "owner flags");
            helper.assertTrue(view.mine().size() == 1 && view.mine().getFirst().name().equals("screen-mine.craft")
                    && view.others().isEmpty(), "an owner sees only their own names: " + view);
            var theirs = (ServiceView.Registry) screens(helper).open(other, helper.absolutePos(pos));
            helper.assertTrue(!theirs.manage() && theirs.deviceId().isEmpty()
                    && theirs.mine().getFirst().name().equals("screen-theirs.craft"), "read-only view: " + theirs);

            helper.assertTrue(act(helper, other, pos, new ServiceAction.Search(" Screen-Mine ")).ok(), "search");
            var found = ((ServiceView.Registry) screens(helper).current(other)).found();
            helper.assertTrue(found.getFirst().name().equals("screen-mine.craft")
                    && found.getFirst().state() == ServiceView.Availability.TAKEN && !found.getFirst().mine()
                    && found.stream().skip(1).allMatch(f -> f.state() == ServiceView.Availability.FREE), "" + found);
            act(helper, other, pos, new ServiceAction.Search("no_such name"));
            helper.assertTrue(((ServiceView.Registry) screens(helper).current(other)).found().getFirst().state()
                    == ServiceView.Availability.BAD_NAME, "bad name");
            act(helper, other, pos, new ServiceAction.Search("a.nowhere"));
            helper.assertTrue(((ServiceView.Registry) screens(helper).current(other)).found().getFirst().state()
                    == ServiceView.Availability.BAD_ENDING, "bad ending");
            refused(helper, act(helper, other, pos, new ServiceAction.Search("a".repeat(65))), "invalid");

            refused(helper, act(helper, other, pos, new ServiceAction.DeleteDomain("screen-mine.craft")), "denied");
            refused(helper, act(helper, other, pos, new ServiceAction.SetPassword("stolen")), "denied");
            refused(helper, act(helper, owner, pos, new ServiceAction.DeleteDomain("screen-theirs.craft")),
                    "operator");
            refused(helper, act(helper, owner, pos, new ServiceAction.SetRack(false)), "invalid");
            refused(helper, act(helper, owner, pos, new ServiceAction.SetPassword("x".repeat(65))), "invalid");
            helper.assertTrue(act(helper, owner, pos, new ServiceAction.SetPassword("hunter22")).ok()
                    && engine.hasDevicePassword(Network.pos(helper, pos)), "password");
            helper.assertTrue(act(helper, owner, pos, new ServiceAction.SetPassword("")).ok()
                    && !engine.hasDevicePassword(Network.pos(helper, pos)), "password removed");

            screens(helper).open(op, helper.absolutePos(pos));
            var operator = (ServiceView.Registry) screens(helper).current(op);
            roundTrip(helper, operator);
            helper.assertTrue(operator.others().stream().anyMatch(d -> d.name().equals("screen-theirs.craft")),
                    "operators see every name");
            int stale = operator.revision();
            register(helper, "screen-late.craft", "");
            refused(helper, screens(helper).act(op, helper.absolutePos(pos), stale,
                    new ServiceAction.DeleteDomain("screen-theirs.craft")), "stale");
            refused(helper, act(helper, op, pos, new ServiceAction.DeleteDomain("never.craft")), "gone");
            helper.assertTrue(act(helper, op, pos, new ServiceAction.DeleteDomain("screen-theirs.craft")).ok()
                    && engine.registry().owner("screen-theirs.craft") == null, "delete");
            helper.assertTrue(act(helper, op, pos, new ServiceAction.RestoreDomain()).ok()
                    && engine.registry().owner("screen-theirs.craft") != null, "undo");
            refused(helper, act(helper, op, pos, new ServiceAction.RestoreDomain()), "gone");

            boolean limited = false;
            for (int i = 0; i < 40; i++) limited |= !act(helper, owner, pos, new ServiceAction.Search("a")).ok();
            helper.assertTrue(limited, "actions are not rate limited");

            other.standAt(helper, new BlockPos(2, 2, 40));
            refused(helper, act(helper, other, pos, new ServiceAction.Search("a")), "out_of_reach");
            refused(helper, act(helper, other, pos, new ServiceAction.Search("a")), "no_screen");
        } finally {
            for (var name : List.of("screen-mine.craft", "screen-theirs.craft", "screen-late.craft")) {
                engine.locked(() -> engine.registry().delete(name));
            }
            server.getPlayerList().getOps().remove(op.getGameProfile());
            owner.leave();
            other.leave();
            op.leave();
        }
        Network.clear(helper, pos);
        helper.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE, batch = "rackscreen")
    public void rackScreenLetsOnlyOperatorsSwitch(GameTestHelper helper) {
        var pos = new BlockPos(2, 2, 2);
        var owner = Players.join(helper, "rackowner", new BlockPos(2, 2, 4));
        var other = Players.join(helper, "rackother", new BlockPos(3, 2, 4));
        var op = Players.join(helper, "rackop", new BlockPos(1, 2, 4));
        var server = helper.getLevel().getServer();
        // The test server's own operator level is 0, so the level is given outright.
        server.getPlayerList().getOps().add(new net.minecraft.server.players.ServerOpListEntry(op.getGameProfile(), 2,
                false));
        var racks = Network.service(helper).racks();
        try {
            racks.list().forEach(stale -> racks.remove(stale.pos()));
            Devices.place(helper, pos, ModContent.SERVER_RACK, owner);
            racks.add(Network.pos(helper, pos), owner.getUUID());

            var view = (ServiceView.Rack) screens(helper).open(owner, helper.absolutePos(pos));
            roundTrip(helper, view);
            helper.assertTrue(view.manage() && !view.operator() && view.everyone() == -1 && view.enabled()
                    && view.interfaceLimit() > 0 && view.owned() == (view.active() ? 1 : 0), "owner: " + view);
            var theirs = (ServiceView.Rack) screens(helper).open(other, helper.absolutePos(pos));
            helper.assertTrue(!theirs.manage() && theirs.kept().isEmpty() && theirs.deviceId().isEmpty()
                    && theirs.owned() == -1 && theirs.interfaces() == -1, "told too much: " + theirs);

            refused(helper, act(helper, other, pos, new ServiceAction.SetRack(false)), "denied");
            refused(helper, act(helper, owner, pos, new ServiceAction.SetRack(false)), "operator");
            screens(helper).open(op, helper.absolutePos(pos));
            int before = screens(helper).current(op).revision();
            helper.assertTrue(act(helper, op, pos, new ServiceAction.SetRack(false)).ok()
                    && !racks.get(Network.pos(helper, pos)).enabled(), "switch off");
            var off = (ServiceView.Rack) screens(helper).current(op);
            helper.assertTrue(!off.enabled() && !off.active() && off.health().sentence().key()
                    .equals("gui.trunkline.rack.health.disabled"), "off view: " + off);
            refused(helper, screens(helper).act(op, helper.absolutePos(pos), before,
                    new ServiceAction.SetRack(false)), "stale");
            helper.assertTrue(act(helper, op, pos, new ServiceAction.SetRack(true)).ok()
                    && racks.get(Network.pos(helper, pos)).enabled(), "switch on");
            helper.setBlock(pos, net.minecraft.world.level.block.Blocks.AIR);
            refused(helper, act(helper, op, pos, new ServiceAction.SetRack(false)), "out_of_reach");
        } finally {
            server.getPlayerList().getOps().remove(op.getGameProfile());
            owner.leave();
            other.leave();
            op.leave();
        }
        Network.clear(helper, pos);
        helper.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void analyzerReportShowsThePathAndNoMore(GameTestHelper helper) {
        var pos = new BlockPos(2, 2, 2);
        var owner = Players.join(helper, "anaowner", new BlockPos(2, 2, 4));
        var other = Players.join(helper, "anaother", new BlockPos(3, 2, 4));
        try {
            Devices.place(helper, pos, ModContent.NETWORK_INTERFACE, owner);
            var alone = (ServiceView.Report) screens(helper).report(owner, helper.absolutePos(pos));
            roundTrip(helper, alone);
            var broken = alone.steps().stream().filter(s -> s.state() == ServiceView.State.BROKEN).findFirst()
                    .orElseThrow();
            helper.assertTrue(broken.title().key().equals("gui.trunkline.step.link")
                    && !broken.fix().key().isEmpty(), "first break: " + broken);
            helper.assertTrue(alone.steps().stream().skip(alone.steps().indexOf(broken) + 1)
                    .allMatch(s -> s.state() == ServiceView.State.UNCHECKED), "after the break: " + alone.steps());

            var theirs = (ServiceView.Report) screens(helper).report(other, helper.absolutePos(pos));
            helper.assertTrue(!theirs.manage() && theirs.steps().stream()
                    .noneMatch(s -> s.title().key().equals("gui.trunkline.step.registry")), "" + theirs);
            refused(helper, act(helper, other, pos, new ServiceAction.SetPassword("x")), "denied");
            refused(helper, act(helper, owner, pos, new ServiceAction.SetPassword("x")), "invalid");

            helper.assertTrue(screens(helper).report(owner, helper.absolutePos(pos.above(3))) == null,
                    "a report about air");
            owner.standAt(helper, new BlockPos(2, 2, 40));
            helper.assertTrue(screens(helper).report(owner, helper.absolutePos(pos)) == null, "from too far");
            owner.standAt(helper, new BlockPos(2, 2, 4));

            Devices.place(helper, pos.south(), ModContent.ACCESS_POINT, owner);
            Network.service(helper).changeSettings(Network.pos(helper, pos.south()), Map.of("ssid", "survey-screen"));
            var survey = (ServiceView.Report) screens(helper).survey(other);
            roundTrip(helper, survey);
            helper.assertTrue(survey.survey() && survey.steps().isEmpty()
                    && survey.networks().stream().anyMatch(n -> n.name().equals("survey-screen")), "" + survey);
        } finally {
            owner.leave();
            other.leave();
        }
        Network.clear(helper, pos, pos.south());
        helper.succeed();
    }
}
