package dev.trunkline.gametest;

import static dev.trunkline.gametest.GameTests.EMPTY_STRUCTURE;

import dev.trunkline.mod.ModContent;
import dev.trunkline.mod.cell.CellService;
import dev.trunkline.mod.cell.CellphoneItem;
import dev.trunkline.mod.gui.phone.PhoneAction;
import dev.trunkline.mod.gui.phone.PhoneScreens;
import dev.trunkline.mod.gui.phone.page.AppsAction;
import dev.trunkline.mod.gui.phone.page.PageAction;
import dev.trunkline.mod.gui.phone.page.SuggestAction;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.item.ItemStack;

/** The server checks behind the cellphone screen and the phone block's screen: every action, and its refusals. */
public final class PhoneScreenGameTests {
    private static final BlockPos ROUTER = new BlockPos(3, 2, 2);
    private static final BlockPos AP = new BlockPos(2, 2, 2);
    private static final BlockPos CABLE = new BlockPos(3, 2, 1);
    private static final BlockPos PHONE = new BlockPos(3, 2, 0);
    private static final BlockPos HERE = new BlockPos(1, 2, 2);
    private static final BlockPos FAR = new BlockPos(1, 2, 60);
    private static final String SSID = "screens-gt";
    private static final String KEY = "sesame-street";
    private static final String ERROR = "gui.trunkline.cell.error.";
    private static final String DONE = "gui.trunkline.cell.toast.";
    /** Longer than the second over which actions are counted. */
    private static final int A_SECOND = 25;

    /** One of every action a screen can send. */
    private static List<PhoneAction> every() {
        return List.of(new PhoneAction.Watch("home", ""), new PhoneAction.Dial("100"), new PhoneAction.Answer("c"),
                new PhoneAction.Decline("c"), new PhoneAction.Resume("c"), new PhoneAction.HangUp("c"),
                new PhoneAction.Mute("c", true), new PhoneAction.Speaker("c", true),
                new PhoneAction.Send("100", "hi"), new PhoneAction.DeleteMessage(1),
                new PhoneAction.SaveContact(0, "Eve", "100", ""),
                new PhoneAction.DeleteContact(1),
                new PhoneAction.DeleteRecent(1), new PhoneAction.ClearRecents(), new PhoneAction.Join(SSID, KEY),
                new PhoneAction.Leave(), new PhoneAction.SignUp("", "Eve"),
                new PhoneAction.SetNumber("100", "", "", "", ""), new PhoneAction.RemoveNumber(),
                new PhoneAction.Settings(1, true, 1), new PhoneAction.Navigate("10.0.0.1"), new PhoneAction.Back(),
                new PhoneAction.Forward(), new PhoneAction.Reload(),
                new PhoneAction.Submit("", 0, List.of(), 0),
                new PhoneAction.Sense("", 0, 0), new PhoneAction.SaveBookmark(0, "t", "10.0.0.1"),
                new PhoneAction.MoveBookmark(1, 1), new PhoneAction.DeleteBookmark(1), new PhoneAction.ClearCookies(),
                new PhoneAction.Reset());
    }

    private static void equal(GameTestHelper helper, String expected, String actual, Object what) {
        helper.assertTrue(expected.equals(actual), what + ": expected \"" + expected + "\", got \"" + actual + "\"");
    }

    /** What an open screen and phones walking together cost: counts, so that the figures do not depend on load. */
    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 600, batch = "cell_cost")
    public void aScreenLooksOnceAndPhonesMovingTogetherRebuildOnce(GameTestHelper helper) {
        var alice = Players.join(helper, "cost-alice", HERE);
        var bob = Players.join(helper, "cost-bob", HERE);
        Devices.place(helper, ROUTER, ModContent.ROUTER, alice);
        Devices.place(helper, AP, ModContent.ACCESS_POINT, alice);
        var network = Network.service(helper);
        network.changeSettings(Network.pos(helper, AP), Map.of("ssid", SSID, "key", KEY, "range", "12"));
        var mine = new ItemStack(ModContent.CELLPHONE);
        var theirs = new ItemStack(ModContent.CELLPHONE);
        alice.getInventory().setItem(0, mine);
        bob.getInventory().setItem(0, theirs);
        var screens = PhoneScreens.of(helper.getLevel().getServer());
        var rebuilds = new long[1];

        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(
                        CellphoneItem.id(mine) != null && CellphoneItem.id(theirs) != null, "no ids"))
                .thenExecute(() -> {
                    CellService.current().join(alice, CellphoneItem.id(mine), SSID, KEY);
                    CellService.current().join(bob, CellphoneItem.id(theirs), SSID, KEY);
                })
                .thenWaitUntil(() -> {
                    helper.assertTrue(CellService.current().state(alice, CellphoneItem.id(mine)).address() != null
                            && CellService.current().state(bob, CellphoneItem.id(theirs)).address() != null,
                            "not on the network");
                })
                .thenExecuteAfter(40, () -> {
                    var id = CellphoneItem.id(mine);
                    screens.open(alice, id);
                    long before = CellService.current().looks();
                    screens.act(alice, id.toString(), 1, new PhoneAction.Watch("home", ""));
                    long looks = CellService.current().looks() - before;
                    helper.assertTrue(looks <= 3, "inventories looked through " + looks + " times for one screen");
                    // Both walk out of range in the same tick.
                    rebuilds[0] = network.engine().work().refreshes();
                    alice.standAt(helper, FAR);
                    bob.standAt(helper, FAR);
                })
                .thenExecuteAfter(1, () -> {
                    long made = network.engine().work().refreshes() - rebuilds[0];
                    helper.assertTrue(made == 1, "network rebuilt " + made + " times in one tick");
                })
                .thenSucceed();
    }

    /**
     * Phones choose their networks every tenth tick. Losing the network on such a tick, and switching off it at the
     * next one, costs one rebuild for all of them, not one for each.
     */
    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 600, batch = "cell_cost_crowd")
    public void phonesLosingTheNetworkOnAChoosingTickRebuildOnce(GameTestHelper helper) {
        var players = new ArrayList<Players.Recorder>();
        var items = new ArrayList<ItemStack>();
        for (int i = 0; i < 4; i++) players.add(Players.join(helper, "crowd-" + i, HERE));
        Devices.place(helper, ROUTER, ModContent.ROUTER, players.get(0));
        Devices.place(helper, AP, ModContent.ACCESS_POINT, players.get(0));
        var network = Network.service(helper);
        network.changeSettings(Network.pos(helper, AP), Map.of("ssid", SSID, "key", KEY, "range", "12"));
        for (var player : players) {
            var item = new ItemStack(ModContent.CELLPHONE);
            player.getInventory().setItem(0, item);
            items.add(item);
        }
        var server = helper.getLevel().getServer();
        var rebuilds = new long[1];

        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(items.stream().allMatch(i -> CellphoneItem.id(i) != null),
                        "no ids"))
                .thenExecute(() -> {
                    for (int i = 0; i < players.size(); i++) {
                        CellService.current().join(players.get(i), CellphoneItem.id(items.get(i)), SSID, KEY);
                    }
                })
                .thenWaitUntil(() -> {
                    for (int i = 0; i < players.size(); i++) {
                        var state = CellService.current().state(players.get(i), CellphoneItem.id(items.get(i)));
                        helper.assertTrue(state.address() != null, "not on the network");
                    }
                })
                .thenIdle(40)
                .thenWaitUntil(() -> helper.assertTrue(server.getTickCount() % 10 == 0, "not a choosing tick yet"))
                .thenExecute(() -> {
                    helper.assertTrue(server.getTickCount() % 10 == 0, "the choosing tick was missed");
                    rebuilds[0] = network.engine().work().refreshes();
                    players.forEach(player -> player.standAt(helper, FAR));
                })
                .thenExecuteAfter(1, () -> {
                    long made = network.engine().work().refreshes() - rebuilds[0];
                    helper.assertTrue(made == 1, "network rebuilt " + made + " times as they left");
                })
                // The next choosing tick, at which every phone gives the network up.
                .thenExecuteAfter(8, () -> rebuilds[0] = network.engine().work().refreshes())
                .thenExecuteAfter(3, () -> {
                    long made = network.engine().work().refreshes() - rebuilds[0];
                    helper.assertTrue(made == 1, "network rebuilt " + made + " times as they gave it up");
                })
                .thenSucceed();
    }

    /** Many phones which start in the same tick cost one rebuild or two together, not some for each. */
    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 600, batch = "cell_cost_arrivals")
    public void phonesStartingTogetherRebuildTogether(GameTestHelper helper) {
        var players = new ArrayList<Players.Recorder>();
        var items = new ArrayList<ItemStack>();
        for (int i = 0; i < 6; i++) players.add(Players.join(helper, "arrive-" + i, HERE));
        // In creative a phone put away stays on for a moment.
        players.forEach(p -> p.setGameMode(net.minecraft.world.level.GameType.SURVIVAL));
        Devices.place(helper, ROUTER, ModContent.ROUTER, players.get(0));
        Devices.place(helper, AP, ModContent.ACCESS_POINT, players.get(0));
        var network = Network.service(helper);
        network.changeSettings(Network.pos(helper, AP), Map.of("ssid", SSID, "key", KEY, "range", "12"));
        for (var player : players) {
            var item = new ItemStack(ModContent.CELLPHONE);
            player.getInventory().setItem(0, item);
            items.add(item);
        }
        var rebuilds = new long[1];

        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(items.stream().allMatch(i -> CellphoneItem.id(i) != null),
                        "no ids"))
                .thenExecute(() -> {
                    for (int i = 0; i < players.size(); i++) {
                        CellService.current().join(players.get(i), CellphoneItem.id(items.get(i)), SSID, KEY);
                    }
                })
                .thenWaitUntil(() -> {
                    for (int i = 0; i < players.size(); i++) {
                        helper.assertTrue(CellService.current()
                                .state(players.get(i), CellphoneItem.id(items.get(i))).address() != null,
                                "not on the network");
                    }
                })
                // Everybody puts the phone away, and later everybody takes it out in one tick.
                .thenExecute(() -> players.forEach(p -> p.getInventory().setItem(0, ItemStack.EMPTY)))
                .thenExecuteAfter(20, () -> {
                    rebuilds[0] = network.engine().work().refreshes();
                    for (int i = 0; i < players.size(); i++) players.get(i).getInventory().setItem(0, items.get(i));
                })
                .thenExecuteAfter(3, () -> {
                    long made = network.engine().work().refreshes() - rebuilds[0];
                    helper.assertTrue(made <= 2, "network rebuilt " + made + " times for " + players.size()
                            + " phones starting together");
                    for (int i = 0; i < players.size(); i++) {
                        var state = CellService.current().state(players.get(i), CellphoneItem.id(items.get(i)));
                        helper.assertTrue(SSID.equals(state.network()), "not joined again: " + state);
                    }
                })
                .thenSucceed();
    }

    /** Many phones which are put away in the same tick cost one rebuild or two together, not one for each. */
    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 600, batch = "cell_cost_departures")
    public void phonesStoppingTogetherRebuildTogether(GameTestHelper helper) {
        var players = new ArrayList<Players.Recorder>();
        var items = new ArrayList<ItemStack>();
        for (int i = 0; i < 6; i++) players.add(Players.join(helper, "depart-" + i, HERE));
        // In creative a phone put away stays on for a moment.
        players.forEach(p -> p.setGameMode(net.minecraft.world.level.GameType.SURVIVAL));
        Devices.place(helper, ROUTER, ModContent.ROUTER, players.get(0));
        Devices.place(helper, AP, ModContent.ACCESS_POINT, players.get(0));
        var network = Network.service(helper);
        network.changeSettings(Network.pos(helper, AP), Map.of("ssid", SSID, "key", KEY, "range", "12"));
        for (var player : players) {
            var item = new ItemStack(ModContent.CELLPHONE);
            player.getInventory().setItem(0, item);
            items.add(item);
        }
        var rebuilds = new long[1];

        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(items.stream().allMatch(i -> CellphoneItem.id(i) != null),
                        "no ids"))
                .thenExecute(() -> {
                    for (int i = 0; i < players.size(); i++) {
                        CellService.current().join(players.get(i), CellphoneItem.id(items.get(i)), SSID, KEY);
                    }
                })
                .thenWaitUntil(() -> {
                    for (int i = 0; i < players.size(); i++) {
                        helper.assertTrue(CellService.current()
                                .state(players.get(i), CellphoneItem.id(items.get(i))).address() != null,
                                "not on the network");
                    }
                })
                .thenIdle(40)
                // Each pair has a page loading, so that each asking phone has a goodbye to send as it stops.
                .thenExecute(() -> {
                    var engine = network.engine();
                    for (int i = 0; i < players.size(); i += 2) {
                        engine.host(CellService.current().hostId(CellphoneItem.id(items.get(i + 1)))).listen(80, 4);
                        var address = CellService.current()
                                .state(players.get(i + 1), CellphoneItem.id(items.get(i + 1))).address();
                        CellService.current().navigate(players.get(i), CellphoneItem.id(items.get(i)),
                                "http://" + address.split("/")[0] + "/");
                    }
                })
                .thenIdle(5)
                .thenExecute(() -> {
                    rebuilds[0] = network.engine().work().refreshes();
                    players.forEach(p -> p.getInventory().setItem(0, ItemStack.EMPTY));
                })
                .thenExecuteAfter(3, () -> {
                    long made = network.engine().work().refreshes() - rebuilds[0];
                    helper.assertTrue(made <= 2, "network rebuilt " + made + " times for " + players.size()
                            + " phones stopping together");
                })
                .thenSucceed();
    }

    /** What is carried is looked through once a tick however often phones are read, and is still believed. */
    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 600, batch = "cell_cost_reads")
    public void manyReadsInOneTickLookOnceAndAPhoneGivenAwayIsGone(GameTestHelper helper) {
        var alice = Players.join(helper, "read-alice", HERE);
        var bob = Players.join(helper, "read-bob", HERE);
        var mine = new ItemStack(ModContent.CELLPHONE);
        var theirs = new ItemStack(ModContent.CELLPHONE);
        alice.getInventory().setItem(0, mine);
        bob.getInventory().setItem(0, theirs);

        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(
                        CellphoneItem.id(mine) != null && CellphoneItem.id(theirs) != null, "no ids"))
                .thenIdle(2)
                .thenExecute(() -> {
                    var cells = CellService.current();
                    var id = CellphoneItem.id(mine);
                    long before = cells.looks();
                    for (int i = 0; i < 20; i++) {
                        cells.state(alice, id);
                        cells.state(bob, CellphoneItem.id(theirs));
                    }
                    long looks = cells.looks() - before;
                    helper.assertTrue(looks <= 1, "inventories looked through " + looks + " times in one tick");
                    // Handed over in the same tick: the next use sees it.
                    alice.getInventory().setItem(0, ItemStack.EMPTY);
                    bob.getInventory().setItem(1, mine);
                    boolean refused = false;
                    try {
                        cells.state(alice, id);
                    } catch (dev.trunkline.core.engine.NetException e) {
                        refused = "not_held".equals(e.code);
                    }
                    helper.assertTrue(refused, "a phone given away still answers its old holder");
                    helper.assertTrue(cells.state(bob, id) != null, "the new holder cannot use it");
                })
                .thenSucceed();
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 600)
    public void everyScreenActionIsCheckedOnTheServer(GameTestHelper helper) {
        var alice = Players.join(helper, "screen-alice", HERE);
        var bob = Players.join(helper, "screen-bob", HERE);
        Devices.place(helper, ROUTER, ModContent.ROUTER, alice);
        Devices.place(helper, AP, ModContent.ACCESS_POINT, alice);
        helper.setBlock(CABLE, ModContent.COPPER_CABLE);
        Devices.place(helper, PHONE, ModContent.PHONE, alice);
        Network.service(helper).changeSettings(Network.pos(helper, AP),
                Map.of("ssid", SSID, "key", KEY, "range", "12"));
        var item = new ItemStack(ModContent.CELLPHONE);
        alice.getInventory().setItem(0, item);
        var server = helper.getLevel().getServer();
        var screens = PhoneScreens.of(server);
        var desk = helper.absolutePos(PHONE);
        var id = new String[1];
        var all = every();
        int half = all.size() / 2;

        var steps = helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(CellphoneItem.id(item) != null, "no id"))
                .thenExecuteAfter(20, () -> {
                    id[0] = CellphoneItem.id(item).toString();
                    // No screen open: only the banner's keys get as far as the phone.
                    for (var action : all.subList(0, 18)) {
                        var key = screens.act(alice, id[0], 1, action).key();
                        if (action instanceof PhoneAction.Answer || action instanceof PhoneAction.Decline) {
                            equal(helper, ERROR + "call_gone", key, action);
                        } else {
                            equal(helper, ERROR + "no_screen", key, action);
                        }
                    }
                    equal(helper, ERROR + "invalid", screens.act(alice, "not-an-id", 1, all.get(1)).key(), "bad id");
                    // Another player naming this phone, from the connection's point of view not the holder.
                    equal(helper, ERROR + "not_held",
                            screens.act(bob, id[0], 1, new PhoneAction.Answer("c")).key(), "bob answers");
                    equal(helper, ERROR + "not_held",
                            screens.act(bob, id[0], 1, new PhoneAction.Decline("c")).key(), "bob declines");
                    // The setup packets come by their own way: a phone which is not open on the screen does nothing.
                    var setup = dev.trunkline.mod.gui.phone.SetupAction.engine("find.craft");
                    for (var player : List.of(alice, bob)) {
                        equal(helper, ERROR + "no_screen", screens.setup().act(player, id[0], 1, setup).key(), "setup");
                    }
                    equal(helper, "gui.trunkline.cell.phoneset.error.invalid",
                            screens.setup().act(alice, "not-an-id", 1, setup).key(), "setup id");
                })
                .thenExecuteAfter(A_SECOND, () -> {
                    for (var action : all.subList(18, all.size())) {
                        equal(helper, ERROR + "no_screen", screens.act(alice, id[0], 1, action).key(), action);
                    }
                });

        // The screen is open, then the phone leaves her inventory: every action is refused.
        for (var part : List.of(all.subList(0, half), all.subList(half, all.size()))) {
            steps = steps.thenExecuteAfter(A_SECOND, () -> {
                for (var action : part) {
                    alice.getInventory().setItem(0, item);
                    screens.open(alice, UUID.fromString(id[0]));
                    helper.assertTrue(screens.current(alice) != null, "not open");
                    alice.getInventory().setItem(0, ItemStack.EMPTY);
                    equal(helper, ERROR + "not_held", screens.act(alice, id[0], 2, action).key(), action);
                }
                alice.getInventory().setItem(0, item);
            });
        }

        steps.thenExecuteAfter(A_SECOND, () -> {
                    screens.open(alice, UUID.fromString(id[0]));
                    java.util.function.BiConsumer<PhoneAction, String> expect = (action, key) ->
                            equal(helper, key, screens.act(alice, id[0], 3, action).key(), action);
                    expect.accept(new PhoneAction.Watch("casino", ""), ERROR + "invalid");
                    expect.accept(new PhoneAction.Watch("contacts", "x".repeat(200)), ERROR + "invalid");
                    expect.accept(new PhoneAction.Join(SSID, "wrong"), ERROR + "denied");
                    expect.accept(new PhoneAction.Join(SSID, KEY), DONE + "joined");
                    expect.accept(new PhoneAction.SaveContact(0, "\u00a7cEve", "100", "n"), DONE + "saved");
                    var contacts = screens.current(alice).contacts();
                    helper.assertTrue(contacts.size() == 1 && contacts.getFirst().name().equals("Eve"),
                            "formatting not removed: " + contacts);
                    int contact = contacts.getFirst().id();
                    expect.accept(new PhoneAction.SaveContact(0, "x".repeat(65), "100", ""), ERROR + "invalid");
                    expect.accept(new PhoneAction.SaveContact(0, "Mal", "12 34!", ""), ERROR + "invalid");
                    expect.accept(new PhoneAction.DeleteContact(contact), DONE + "deleted");
                    helper.assertTrue(screens.current(alice).contacts().isEmpty(), "still there");
                    expect.accept(new PhoneAction.SaveBookmark(0, "Home", "10.0.0.1"), DONE + "saved");
                    int bookmark = screens.current(alice).bookmarks().getFirst().id();
                    expect.accept(new PhoneAction.MoveBookmark(bookmark, 1), "");
                    expect.accept(new PhoneAction.DeleteBookmark(bookmark), DONE + "deleted");
                    helper.assertTrue(screens.current(alice).bookmarks().isEmpty(), "still there");
                    expect.accept(new PhoneAction.Settings(2, true, 3), "");
                    helper.assertTrue(screens.current(alice).wallpaper() == 3 && screens.current(alice).silent(),
                            "settings not stored");
                    expect.accept(new PhoneAction.HangUp("stale"), ERROR + "call_gone");
                    expect.accept(new PhoneAction.Mute("stale", true), ERROR + "call_gone");
                    expect.accept(new PhoneAction.Speaker("stale", true), ERROR + "call_gone");
                    expect.accept(new PhoneAction.Resume("stale"), ERROR + "call_gone");
                    expect.accept(new PhoneAction.Submit("elsewhere", 0, List.of(), 0), ERROR + "page_changed");
                })
                .thenExecuteAfter(A_SECOND, () -> {
                    screens.open(alice, UUID.fromString(id[0]));
                    var refused = new ArrayList<PhoneAction>(List.of(new PhoneAction.Send("", "hi"),
                            new PhoneAction.Send("100", "x".repeat(600)), new PhoneAction.Dial("x".repeat(200)),
                            new PhoneAction.DeleteMessage(999),
                            new PhoneAction.Navigate("x".repeat(600)),
                            new PhoneAction.SetNumber("not a number", "", "", "", "")));
                    for (var action : refused) {
                        var outcome = screens.act(alice, id[0], 4, action);
                        helper.assertTrue(!outcome.ok(), action + " was accepted");
                    }
                    // Too many actions in one second.
                    var last = "";
                    for (int i = 0; i < 25; i++) {
                        last = screens.act(alice, id[0], 5, new PhoneAction.Watch("home", "")).key();
                    }
                    equal(helper, ERROR + "too_fast", last, "rate");
                    equal(helper, "", screens.act(alice, id[0], 6, new PhoneAction.Close()).key(), "close");
                    helper.assertTrue(screens.current(alice) == null, "still open");
                })
                // ---- the phone block ----
                .thenExecuteAfter(A_SECOND, () -> {
                    for (var action : all.subList(0, half)) {
                        equal(helper, ERROR + "no_screen", screens.deskAct(alice, desk, 1, action).key(), action);
                    }
                    alice.standAt(helper, FAR);
                    helper.assertTrue(screens.openDesk(alice, desk) == null, "opened from far away");
                    alice.standAt(helper, HERE);
                    for (var action : all.subList(0, half)) {
                        helper.assertTrue(screens.openDesk(alice, desk) != null, "did not open");
                        alice.standAt(helper, FAR);
                        equal(helper, ERROR + "out_of_reach", screens.deskAct(alice, desk, 2, action).key(), action);
                        alice.standAt(helper, HERE);
                    }
                })
                .thenExecuteAfter(A_SECOND, () -> {
                    for (var action : all.subList(half, all.size())) {
                        helper.assertTrue(screens.openDesk(alice, desk) != null, "did not open");
                        alice.standAt(helper, FAR);
                        equal(helper, ERROR + "out_of_reach", screens.deskAct(alice, desk, 2, action).key(), action);
                        alice.standAt(helper, HERE);
                    }
                })
                .thenExecuteAfter(A_SECOND, () -> {
                    var seen = screens.openDesk(bob, desk);
                    helper.assertTrue(seen != null && !seen.manage() && seen.exchange().isEmpty(),
                            "a stranger may set up the phone: " + seen);
                    for (var action : List.of(new PhoneAction.SetNumber("666", "", "", "", ""),
                            new PhoneAction.RemoveNumber(), new PhoneAction.DeleteRecent(1),
                            new PhoneAction.ClearRecents())) {
                        var outcome = screens.deskAct(bob, desk, 3, action);
                        helper.assertTrue(!outcome.ok(), "a stranger could " + action);
                    }
                    helper.assertTrue(screens.openDesk(alice, desk).manage(), "the owner may not set up");
                    java.util.function.BiConsumer<PhoneAction, String> expect = (action, key) ->
                            equal(helper, key, screens.deskAct(alice, desk, 4, action).key(), action);
                    expect.accept(new PhoneAction.SetNumber("300", "", "10.0.9.9", "", "pw"), DONE + "saved");
                    helper.assertTrue(screens.currentDesk(alice).number().equals("300"), "no number");
                    expect.accept(new PhoneAction.HangUp("stale"), ERROR + "call_gone");
                    expect.accept(new PhoneAction.Mute("stale", true), ERROR + "call_gone");
                    expect.accept(new PhoneAction.Answer("stale"), ERROR + "call_gone");
                    expect.accept(new PhoneAction.Resume("stale"), ERROR + "call_gone");
                    expect.accept(new PhoneAction.Decline("stale"), ERROR + "call_gone");
                    expect.accept(new PhoneAction.ClearRecents(), DONE + "deleted");
                    expect.accept(new PhoneAction.DeleteRecent(1), DONE + "deleted");
                    expect.accept(new PhoneAction.Navigate("10.0.0.1"), ERROR + "invalid");
                    helper.assertTrue(!screens.deskAct(alice, desk, 5,
                            new PhoneAction.Dial("x".repeat(200))).ok(), "long target accepted");
                    expect.accept(new PhoneAction.RemoveNumber(), DONE + "number_removed");
                    expect.accept(new PhoneAction.Close(), "");
                    helper.assertTrue(screens.currentDesk(alice) == null, "still open");
                    alice.leave();
                    bob.leave();
                })
                .thenSucceed();
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 200)
    public void pagesNeedAnOpenScreenAndAPhoneResetsToNew(GameTestHelper helper) {
        var alice = Players.join(helper, "page-alice", HERE);
        var item = new ItemStack(ModContent.CELLPHONE);
        alice.getInventory().setItem(0, item);
        var screens = PhoneScreens.of(helper.getLevel().getServer());
        var home = new PageAction.Suggest(new SuggestAction.SetHome("town.craft"));

        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(CellphoneItem.id(item) != null, "no id"))
                .thenExecuteAfter(20, () -> {
                    var id = CellphoneItem.id(item);
                    var phone = id.toString();
                    equal(helper, ERROR + "no_screen", screens.pageAct(alice, phone, 1, home).key(), "closed");
                    equal(helper, ERROR + "invalid", screens.pageAct(alice, "no", 1, home).key(), "bad id");
                    screens.open(alice, id);
                    equal(helper, "", screens.act(alice, phone, 2, new PhoneAction.Watch("suggest", "")).key(),
                            "watch");
                    equal(helper, "", screens.pageAct(alice, phone, 3, home).key(), "homepage");
                    var data = CellService.current().data(alice, id);
                    equal(helper, "http://town.craft/", data.home(), "stored");
                    // Nothing is suggested here, and an unknown kind is nothing either.
                    equal(helper, ERROR + "not_found",
                            screens.pageAct(alice, phone, 4, new PageAction.Suggest(new SuggestAction.Use("casino")))
                                    .key(), "unknown kind");
                    // A claim or install is only taken from the secure page on screen.
                    equal(helper, ERROR + "page_changed", screens.pageAct(alice, phone, 5,
                            new PageAction.Apps(new AppsAction.Look("https://bank.craft/"))).key(), "no page");

                    equal(helper, DONE + "saved", screens.act(alice, phone, 7,
                            new PhoneAction.SaveContact(0, "Eve", "100", "")).key(), "contact");
                    equal(helper, DONE + "saved", screens.act(alice, phone, 8,
                            new PhoneAction.SetNumber("100", "tel.craft", "10.0.9.9", "", "pw")).key(), "number");
                    equal(helper, DONE + "reset", screens.act(alice, phone, 9, new PhoneAction.Reset()).key(),
                            "reset");
                    var view = screens.current(alice);
                    helper.assertTrue(view.contacts().isEmpty() && view.number().isEmpty(), "not new: " + view);
                    equal(helper, "", data.home(), "homepage kept");
                    equal(helper, id.toString(), CellphoneItem.id(item).toString(), "the same phone");
                    alice.leave();
                })
                .thenSucceed();
    }
}
