package dev.trunkline.gametest;

import static dev.trunkline.gametest.GameTests.EMPTY_STRUCTURE;

import dev.trunkline.core.addr.Ip4;
import dev.trunkline.mod.ModContent;
import dev.trunkline.mod.block.DeviceBlockEntity;
import dev.trunkline.mod.gui.screen.RouterView;
import dev.trunkline.mod.gui.screen.ScreenAction;
import dev.trunkline.mod.gui.screen.WirelessAction;
import dev.trunkline.mod.item.AnalyzerItem;
import java.nio.charset.StandardCharsets;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

/** Screens, permissions and the analyzer. */
public final class DeviceGameTests {
    /** The router's screen (see also ScreenGameTests) and the console command next to it. */
    @GameTest(template = EMPTY_STRUCTURE)
    public void routerScreenServesItsOwnerAndRefusesOthers(GameTestHelper helper) {
        var router = new BlockPos(2, 2, 2);
        var cable = router.west();
        var engine = Network.engine(helper);
        var screens = Network.service(helper).screens();
        var owner = Players.join(helper, "owner", new BlockPos(2, 2, 4));
        var other = Players.join(helper, "other", new BlockPos(3, 2, 4));
        try {
            Devices.place(helper, router, ModContent.ROUTER, owner);
            helper.setBlock(cable, ModContent.COPPER_CABLE);
            var node = Network.pos(helper, router);
            var at = helper.absolutePos(router);

            helper.assertTrue(!screens.act(other, at, 0, new ScreenAction.SetPassword("stolen")).ok(),
                    "an action without a screen was accepted");
            helper.assertTrue(!((RouterView) screens.open(other, at)).manage(), "another player may manage");
            helper.assertTrue(!screens.act(other, at, screens.current(other).revision(),
                    new ScreenAction.SetPassword("stolen")).ok(), "another player set the password");
            helper.assertTrue(!engine.hasDevicePassword(node), "a password was set");

            var view = (RouterView) screens.open(owner, at);
            helper.assertTrue(view.manage() && view.ports().size() == 6, "owner's screen: " + view);
            var save = screens.act(owner, at, view.revision(), new ScreenAction.SavePort(4, "", true, false,
                    "10.44.0.1/24", true, "10.44.0.20", "10.44.0.30", List.of("10.255.0.53")));
            helper.assertTrue(save.ok(), "port save: " + save);
            var port = engine.router(node).ports().get(4).config();
            helper.assertTrue(port.address().toString().equals("10.44.0.1/24") && !port.auto()
                    && port.rangeStart().equals(Ip4.parse("10.44.0.20")) && port.dns().size() == 1, "port: " + port);
            helper.assertTrue(screens.act(owner, at, screens.current(owner).revision(),
                    new ScreenAction.SetPassword("hunter22")).ok(), "set");
            helper.assertTrue(engine.unlockDevice(7001, node, "hunter22".getBytes(StandardCharsets.UTF_8)),
                    "the password set in the screen does not unlock");
            helper.assertTrue(!other.type("trunkline password clear " + coords(helper, router)),
                    "another player removed the password");
            helper.assertTrue(engine.unlockDevice(7002, node, "hunter22".getBytes(StandardCharsets.UTF_8)), "kept");
        } finally {
            screens.close(other);
            screens.close(owner);
            owner.leave();
            other.leave();
        }
        Network.clear(helper, router, cable);
        helper.succeed();
    }

    private static String coords(GameTestHelper helper, BlockPos relative) {
        var at = helper.absolutePos(relative);
        return at.getX() + " " + at.getY() + " " + at.getZ();
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void accessPointSettingsKeepTheKeySecret(GameTestHelper helper) {
        var pos = new BlockPos(2, 2, 2);
        var owner = Players.join(helper, "apowner", new BlockPos(2, 2, 4));
        var other = Players.join(helper, "apother", new BlockPos(3, 2, 4));
        try {
            Devices.place(helper, pos, ModContent.ACCESS_POINT, owner);
            var engine = Network.engine(helper);
            var node = Network.pos(helper, pos);
            helper.assertTrue(engine.node(node).attribute("ssid").startsWith("net-"), "no default name");

            var screens = Network.service(helper).screens();
            var at = helper.absolutePos(pos);
            var opened = screens.open(owner, at);
            helper.assertTrue(screens.act(owner, at, opened.revision(), new ScreenAction.SetName("gui-lab")).ok()
                    && screens.act(owner, at, screens.current(owner).revision(), new ScreenAction.Wireless(
                            new WirelessAction.SetSecurity(false, "correct horse"))).ok(), "save");
            helper.assertTrue(engine.node(node).attribute("ssid").equals("gui-lab")
                    && engine.node(node).attribute("key").equals("correct horse"), "settings not applied");
            helper.assertTrue(!screens.current(owner).toString().contains("correct horse"),
                    "the key was sent to the screen");
            helper.assertTrue(screens.act(owner, at, screens.current(owner).revision(),
                    new ScreenAction.SetName("gui-lab2")).ok(), "rename");
            helper.assertTrue(engine.node(node).attribute("key").equals("correct horse"), "a rename lost the key");
            var entity = (DeviceBlockEntity) helper.getLevel().getBlockEntity(helper.absolutePos(pos));
            helper.assertTrue("gui-lab2".equals(entity.settings().get("ssid")), "the block kept no copy");
            // Clients are told the accent colour and nothing else.
            var sent = entity.getUpdateTag(helper.getLevel().registryAccess());
            helper.assertTrue(sent.getAllKeys().equals(java.util.Set.of("accent")), "sent to clients: " + sent);

            // A node lost by the network comes back with its settings, not as an open network.
            engine.remove(node);
            Network.service(helper).reconcile(helper.getLevel(),
                    new net.minecraft.world.level.ChunkPos(helper.absolutePos(pos)));
            helper.assertTrue(engine.node(node) != null && engine.node(node).attribute("key").equals("correct horse")
                    && engine.node(node).attribute("owner").equals(owner.getUUID().toString()), "not restored");

            var seen = screens.open(other, at);
            helper.assertTrue(seen != null && !seen.manage() && !seen.toString().contains("correct horse")
                    && !screens.act(other, at, seen.revision(), new ScreenAction.SetName("taken")).ok(),
                    "another player could change the access point");
        } finally {
            owner.leave();
            other.leave();
        }
        Network.clear(helper, pos);
        helper.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void analyzerExplainsWhatIsWrong(GameTestHelper helper) {
        var pos = new BlockPos(2, 2, 2);
        var owner = Players.join(helper, "checker", new BlockPos(2, 2, 4));
        try {
            Devices.place(helper, pos, ModContent.NETWORK_SWITCH, owner);
            var stack = new ItemStack(ModContent.NETWORK_ANALYZER);
            owner.setItemInHand(InteractionHand.MAIN_HAND, stack);
            var at = helper.absolutePos(pos);
            var context = new UseOnContext(owner, InteractionHand.MAIN_HAND,
                    new BlockHitResult(Vec3.atCenterOf(at), Direction.UP, at, false));
            stack.useOn(context);
            var text = keys(owner);
            helper.assertTrue(text.contains("diag.trunkline.fail") && text.contains("diag.trunkline.next")
                    && !text.contains("diag.trunkline.healthy"), "unconnected switch: " + text);

            helper.setBlock(pos.east(), ModContent.COPPER_CABLE);
            helper.setBlock(pos.east(2), ModContent.NETWORK_SWITCH);
            owner.messages.clear();
            stack.useOn(context);
            text = keys(owner);
            helper.assertTrue(text.contains("diag.trunkline.healthy"), "connected switch: " + text);

            Devices.place(helper, pos.south(), ModContent.ACCESS_POINT, owner);
            Network.service(helper).changeSettings(Network.pos(helper, pos.south()), java.util.Map.of("ssid", "survey-me"));
            var survey = AnalyzerItem.survey(Network.service(helper), owner).toString();
            helper.assertTrue(survey.contains("survey-me"), "survey: " + survey);
        } finally {
            owner.leave();
        }
        Network.clear(helper, pos, pos.east(), pos.east(2), pos.south());
        helper.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void theRouterScreenKeepsSuggestionsAndOffersTransit(GameTestHelper helper) {
        var router = new BlockPos(2, 2, 2);
        var owner = Players.join(helper, "ispowner", new BlockPos(2, 2, 4));
        var screens = Network.service(helper).screens();
        try {
            Devices.place(helper, router, ModContent.ROUTER, owner);
            var engine = Network.engine(helper);
            var node = Network.pos(helper, router);
            var at = helper.absolutePos(router);
            var view = screens.open(owner, at);
            helper.assertTrue(screens.act(owner, at, view.revision(),
                    new ScreenAction.SetSuggestions("start.isp.craft", "", "")).ok(), "suggestions");
            helper.assertTrue("start.isp.craft".equals(((RouterView) screens.open(owner, at)).business().home()),
                    "the suggestion is not shown");
            var other = "02:00:00:00:00:07";
            helper.assertTrue(screens.act(owner, at, screens.current(owner).revision(),
                    new ScreenAction.OfferTransit(other, 20_000, -1)).ok(), "offer");
            var deals = ((RouterView) screens.open(owner, at)).business().deals();
            helper.assertTrue(deals.size() == 1 && deals.getFirst().selling() && !deals.getFirst().accepted(),
                    "deals: " + deals);
            helper.assertTrue(screens.act(owner, at, screens.current(owner).revision(),
                    new ScreenAction.ChangeTransit(other, ScreenAction.TransitStep.REMOVE)).ok(), "remove");
            var id = engine.router(node).deviceId();
            helper.assertTrue(engine.locked(() -> engine.transit().sold(id)).isEmpty(), "still offered");
        } finally {
            screens.close(owner);
            owner.leave();
        }
        Network.clear(helper, router);
        helper.succeed();
    }

    /** A SIM keeps its number for the phone it is in; an earlier copy of the item or of the phone does not. */
    @GameTest(template = EMPTY_STRUCTURE)
    public void aSimKeepsItsNumberAndACopyIsDead(GameTestHelper helper) {
        var sims = dev.trunkline.mod.cell.Sims.get(helper.getLevel().getServer());
        var sim = java.util.UUID.randomUUID();
        var first = java.util.UUID.randomUUID();
        var second = java.util.UUID.randomUUID();
        var phone = new ItemStack(ModContent.CELLPHONE);
        phone.set(dev.trunkline.mod.cell.SimCardItem.SIM, new dev.trunkline.mod.cell.SimCardItem.Ref(sim, 2));
        helper.assertTrue(sims.config(first, phone) == null, "a blank SIM has no number");
        sims.store(first, phone, new dev.trunkline.core.phone.PhoneConfig("1000", "tel.craft", "tel.craft", "sim.1000",
                "secret".getBytes(StandardCharsets.UTF_8)));
        helper.assertTrue("1000".equals(sims.config(first, phone).number()), "the number is not on the SIM");
        helper.assertTrue(sims.config(second, phone.copy()) == null, "a copy of the phone has the number too");
        var earlier = phone.copy();
        earlier.set(dev.trunkline.mod.cell.SimCardItem.SIM, new dev.trunkline.mod.cell.SimCardItem.Ref(sim, 1));
        helper.assertTrue(sims.config(first, earlier) == null, "an earlier insertion still works");
        helper.assertTrue(sims.config(first, new ItemStack(ModContent.CELLPHONE)) == null, "no SIM, no number");
        helper.succeed();
    }

    private static java.util.List<String> keys(Players.Recorder player) {
        return player.messages.stream().map(m -> m.getContents() instanceof
                net.minecraft.network.chat.contents.TranslatableContents t ? t.getKey() : m.getString()).toList();
    }
}
