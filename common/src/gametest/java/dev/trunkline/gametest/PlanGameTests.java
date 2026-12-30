package dev.trunkline.gametest;

import static dev.trunkline.gametest.GameTests.EMPTY_STRUCTURE;

import dev.trunkline.core.service.CustomerBook.Change;
import dev.trunkline.core.service.AccessRules;
import dev.trunkline.mod.ModContent;
import dev.trunkline.mod.cell.web.WebApps;
import dev.trunkline.mod.cell.web.WebBrowser;
import dev.trunkline.mod.cell.CellService;
import dev.trunkline.mod.cell.CellphoneItem;
import dev.trunkline.mod.cell.web.WebPage;
import dev.trunkline.demo.DemoManager;
import dev.trunkline.mod.gui.phone.page.AppsAction;
import dev.trunkline.mod.net.Positions;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;

/**
 * A cellphone on the demonstration's Wi-Fi behind a router which wants a plan, with a bank and a provider which are
 * examples/business copied onto two computers: no plan, the provider's page, a deposit, linking the phone, buying,
 * confirming on the phone, the blocked site, the plan running out.
 */
public final class PlanGameTests {
    private static final BlockPos ORIGIN = new BlockPos(6000, 120, 6000);
    private static final String NEEDS_PLAN = "This network needs a service before you can open this site.";
    private static final String BANK = "plan-bank.craft";
    private static final String NET = "plan-net.craft";
    private static final String PASSWORD = "buyer-secret";

    /**
     * On the north network of the demonstration, against the origin: the provider's computer on top of the router,
     * which it needs as a peripheral, and the bank's beside the cable with its vault on top and its counter behind.
     */
    private static final BlockPos ISP_NIC = ORIGIN.offset(1, 1, 2);
    private static final BlockPos ISP = ORIGIN.offset(0, 1, 2);
    private static final BlockPos BANK_NIC = ORIGIN.offset(16, 0, 3);
    private static final BlockPos BANK_AT = ORIGIN.offset(16, 1, 3);
    private static final BlockPos VAULT = BANK_AT.above();
    private static final BlockPos COUNTER = BANK_AT.south();

    /** Registers DOMAIN, writes SETTINGS and runs the example's PROGRAM from a copy on this computer's disk. */
    private static final String STARTUP = """
            local ok, problem = pcall(function()
              local net = require('trunkline.net')
              local registry = require('trunkline.registry')
              local address
              repeat
                sleep(0.5)
                address = net.localAddress()
              until address
              assert(registry.register('DOMAIN'))
              assert(registry.setRecords('DOMAIN', { { n = 'DOMAIN', t = 'A', a = address, ttl = 60 } }))
              fs.copy('/rom/trunkline-test/business', '/business')
              -- The bank and the provider need the accounts and desk packages, as examples/business says.
              for _, name in ipairs({ 'members', 'desk' }) do
                if not fs.exists('/pkg/' .. name) then fs.copy('/rom/trunkline-test/' .. name, '/pkg/' .. name) end
              end
              assert(require('trunkline.store').writeTable('SETTINGS', CONFIG))
              os.setComputerLabel('ready')
              assert(shell.run('PROGRAM'), 'PROGRAM stopped')
            end)
            if not ok then os.setComputerLabel('E ' .. tostring(problem)) end
            """;

    static String startup(String domain, String program, String settings, String config) {
        return STARTUP.replace("DOMAIN", domain).replace("PROGRAM", program).replace("SETTINGS", settings)
                .replace("CONFIG", config);
    }

    private static void set(GameTestHelper helper, BlockPos pos, Block block) {
        helper.getLevel().setBlockAndUpdate(pos, block.defaultBlockState());
    }

    private static void clearAdded(GameTestHelper helper) {
        for (var pos : List.of(COUNTER, VAULT, BANK_AT, BANK_NIC, ISP, ISP_NIC)) {
            if (helper.getLevel().getBlockEntity(pos) instanceof Container chest) chest.clearContent();
            set(helper, pos, Blocks.AIR);
        }
    }

    private static void force(GameTestHelper helper, boolean forced) {
        for (int x = (ORIGIN.getX() - 2) >> 4; x <= (ORIGIN.getX() + 16) >> 4; x++) {
            for (int z = (ORIGIN.getZ() - 2) >> 4; z <= (ORIGIN.getZ() + 14) >> 4; z++) {
                helper.getLevel().setChunkForced(x, z, forced);
            }
        }
    }

    /** Not helper.relativePos, which mirrors positions around the structure in this version. */
    static BlockPos relative(GameTestHelper helper, BlockPos absolute) {
        return absolute.subtract(helper.absolutePos(BlockPos.ZERO));
    }

    static boolean command(GameTestHelper helper, String command) {
        var server = helper.getLevel().getServer();
        var result = new boolean[1];
        var source = server.createCommandSourceStack().withSuppressedOutput()
                .withCallback((success, value) -> result[0] = success && value > 0);
        server.getCommands().performPrefixedCommand(source, command);
        return result[0];
    }

    private static String address(Phone phone) {
        try {
            return phone.cells().state(phone.player, phone.id).address();
        } catch (dev.trunkline.core.engine.NetException e) {
            throw new AssertionError(e.code);
        }
    }

    /** A cellphone's browser as a test drives it; the shop's test drives one too. */
    static final class Phone {
        final GameTestHelper helper;
        Players.Recorder player;
        UUID id;
        long asked;

        Phone(GameTestHelper helper) {
            this.helper = helper;
        }

        CellService cells() {
            return CellService.current();
        }

        void open(String url) {
            asked = helper.getTick();
            cells().navigate(player, id, url);
        }

        static String text(WebPage page) {
            var out = new StringBuilder();
            if (page != null) {
                for (var block : page.blocks()) block.spans().forEach(s -> out.append(s.text()).append(' '));
            }
            return out.toString();
        }

        String seen() {
            var web = cells().web(player, id);
            var page = web.page();
            return "loading=" + web.loading() + " " + (page == null ? "none"
                    : page.url() + " error=" + page.error() + " " + text(page) + " forms=" + page.forms());
        }

        /** Waits for a page whose text, or a form of which, matches. */
        WebPage page(String pattern) {
            var web = cells().web(player, id);
            var page = web.page();
            helper.assertTrue(!web.loading() && page != null
                    && Pattern.compile(pattern).matcher(text(page) + " " + page.forms() + " " + page.url()).find(),
                    "waiting for " + pattern + ": " + seen());
            return page;
        }

        /** The address of the first link on the page which holds {@code part}, or null. */
        String link(String part) {
            var page = cells().web(player, id).page();
            return page == null ? null : page.blocks().stream().flatMap(block -> block.spans().stream())
                    .map(WebPage.Span::link).filter(link -> link != null && link.contains(part)).findFirst()
                    .orElse(null);
        }

        /** The value of a form field of the page. */
        String field(String name) {
            return cells().web(player, id).page().forms().stream().flatMap(f -> f.fields().stream())
                    .filter(f -> f.name().equals(name)).findFirst().orElseThrow().value();
        }

        /** Taps the page's confirm link; the request's id. */
        String confirm() {
            var link = link("trunkline:confirm?id=");
            helper.assertTrue(link != null, "nothing to confirm: " + seen());
            var request = link.substring(link.indexOf('=') + 1);
            cells().openConfirm(player, id, cells().web(player, id).page().url(), request);
            return request;
        }

        void sheet(String state, String text) {
            var asked = cells().question(player, id);
            helper.assertTrue(asked.state().equals(state) && (text == null || asked.text().contains(text)),
                    "sheet: " + asked);
        }

        /** Submits the first form holding every given field, by name. */
        void submit(Map<String, String> values) {
            var page = cells().web(player, id).page();
            for (int f = 0; f < page.forms().size(); f++) {
                var fields = page.forms().get(f).fields();
                var typed = new LinkedHashMap<Integer, String>();
                for (int i = 0; i < fields.size(); i++) {
                    var value = values.get(fields.get(i).name());
                    if (value != null) typed.put(i, value);
                }
                if (typed.size() == values.size()) {
                    asked = helper.getTick();
                    helper.assertTrue(cells().submit(player, id, f, typed, -1), "not sent: " + seen());
                    return;
                }
            }
            helper.fail("no form with " + values.keySet() + ": " + seen());
        }
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 10 * LuaPacing.TIMEOUT_TICKS, batch = "plans")
    public void aPhoneWithoutAPlanIsToldAndCanBuyOne(GameTestHelper helper) {
        var level = helper.getLevel();
        force(helper, true);
        var demo = new DemoManager(Network.service(helper));
        if (demo.built()) helper.assertTrue(command(helper, "trunkline demo remove"), "old one not removed");
        helper.assertTrue(command(helper, "trunkline demo build " + ORIGIN.getX() + " " + ORIGIN.getY() + " "
                + ORIGIN.getZ()), "not built");
        var built = new DemoManager(Network.service(helper));
        var site = built.southDomain();
        var portal = "https://" + NET + "/";
        var bank = "https://" + BANK;
        var phone = new Phone(helper);
        var item = new ItemStack(ModContent.CELLPHONE);
        var router = Positions.node(level, built.position("router-north"));
        var bankComputer = new int[1];
        var request = new String[1];
        var waiting = new String[1];

        helper.startSequence()
                .thenWaitUntil(LuaPacing.paced(() -> {
                    var failing = built.status().stream().filter(line -> !line.ok()).toList();
                    helper.assertTrue(failing.isEmpty(), "not ready: " + failing);
                }))
                .thenExecute(() -> {
                    set(helper, ISP_NIC, ModContent.NETWORK_INTERFACE);
                    set(helper, BANK_NIC, ModContent.NETWORK_INTERFACE);
                    set(helper, VAULT, Blocks.CHEST);
                    set(helper, COUNTER, Blocks.CHEST);
                    bankComputer[0] = TestComputers.boot(helper, relative(helper, BANK_AT), "computer_normal",
                            startup(BANK, "/business/bank/bank.lua", "/etc/bank.cfg", "{ domain = '" + BANK
                                    + "', name = 'Test Bank', vault = 'top', counter = 'back', unit = 'emeralds',"
                                    + " money = { { item = 'minecraft:emerald', value = 1 } },"
                                    + " accounts = { buyer = '" + PASSWORD + "', net = 'provider-secret' } }"));
                    TestComputers.boot(helper, relative(helper, ISP), "computer_normal",
                            startup(NET, "/business/isp/isp.lua", "/etc/isp.cfg", "{ domain = '" + NET
                                    + "', name = 'Test Net', bank = '" + BANK + "', account = 'net', password = '"
                                    + built.passwords().get("router-north") + "', plans = { { name = 'Day',"
                                    + " price = 3, rate = 100000, allowance = 5000000, minutes = 10 } } }"));
                })
                .thenWaitUntil(LuaPacing.paced(() -> {
                    Network.expectLabel(helper, relative(helper, BANK_AT), "ready");
                    Network.expectLabel(helper, relative(helper, ISP), "ready");
                }))
                .thenExecute(() -> {
                    // Who sells plans is a player's business: the router only needs an address to name. The bank
                    // and the provider are on this router's own network, which no plan is asked for.
                    Network.engine(helper).router(router).setRules(new AccessRules(false, portal, List.of()));
                    phone.player = Players.join(helper, "plan-buyer", BlockPos.ZERO);
                    var at = Vec3.atBottomCenterOf(built.position("access-point").north());
                    phone.player.moveTo(at.x, at.y, at.z, 0, 0);
                    phone.player.getInventory().setItem(0, item);
                })
                .thenWaitUntil(() -> helper.assertTrue(CellphoneItem.id(item) != null, "no id"))
                .thenExecute(() -> {
                    phone.id = CellphoneItem.id(item);
                    phone.cells().join(phone.player, phone.id, "Trunkline-Demo", "");
                    // At once, while the network has only just been joined.
                    phone.open("http://" + site + "/");
                })
                .thenWaitUntil(LuaPacing.paced(() -> phone.page(NEEDS_PLAN)))
                .thenExecute(() -> {
                    helper.assertTrue(helper.getTick() - phone.asked < 60, "took " + (helper.getTick() - phone.asked));
                    helper.assertTrue(phone.cells().signUpPage(phone.player, phone.id).equals(portal),
                            "no plans page offered");
                    // Money in at the bank's counter.
                    phone.open(bank + "/counter");
                })
                .thenWaitUntil(LuaPacing.paced(() -> phone.page("name=password")))
                .thenExecute(() -> phone.submit(Map.of("name", "buyer", "password", PASSWORD)))
                .thenWaitUntil(LuaPacing.paced(() -> phone.page("number on the bank's screen")))
                .thenExecute(() -> {
                    ((Container) level.getBlockEntity(COUNTER)).setItem(0, new ItemStack(Items.EMERALD, 10));
                    var number = TestComputers.read(helper, bankComputer[0], "srv/bank/counter").strip();
                    helper.assertTrue(number.matches("[0-9]{4}"), "counter number: " + number);
                    phone.submit(Map.of("code", number));
                })
                .thenWaitUntil(LuaPacing.paced(() -> phone.page("In the counter")))
                .thenExecute(() -> phone.submit(Map.of("seen", phone.field("seen"))))
                .thenWaitUntil(LuaPacing.paced(() -> phone.page("Deposited 10")))
                // Link the phone: the bank's pages become an app, and one confirmation gives the bank its key.
                .thenExecute(() -> phone.open(bank + "/link"))
                .thenWaitUntil(LuaPacing.paced(() -> phone.page("Link this phone")))
                .thenExecute(() -> phone.cells().apps(phone.player, phone.id, new AppsAction.Look(
                        phone.cells().web(phone.player, phone.id).page().url())))
                .thenWaitUntil(LuaPacing.paced(() -> helper.assertTrue(WebApps.get(level.getServer())
                        .view(phone.player, phone.id, false).offer().host().equals(BANK), "no offer: " + phone.seen())))
                .thenExecute(() -> {
                    phone.cells().apps(phone.player, phone.id, new AppsAction.Take(BANK, false));
                    request[0] = phone.confirm();
                })
                .thenWaitUntil(LuaPacing.paced(() -> phone.sheet("ready", "Link this phone to the account buyer")))
                .thenExecute(() -> phone.cells().answerConfirm(phone.player, phone.id, request[0], true, "", e -> {
                }))
                .thenWaitUntil(LuaPacing.paced(() -> phone.sheet("done", null)))
                // The provider's page, as the See plans button opens it.
                .thenExecute(() -> phone.open(phone.cells().signUpPage(phone.player, phone.id)))
                .thenWaitUntil(LuaPacing.paced(() -> phone.page("name=plan")))
                .thenExecute(() -> phone.submit(Map.of("plan", "1")))
                .thenWaitUntil(LuaPacing.paced(() -> phone.page("name=order")))
                .thenExecute(() -> phone.submit(Map.of("order", phone.field("order"))))
                .thenWaitUntil(LuaPacing.paced(() -> phone.page("/wait")))
                .thenExecute(() -> waiting[0] = phone.cells().web(phone.player, phone.id).page().url())
                // A phone loads only so many pages in a time; a person takes this long to find the next one.
                .thenIdle(WebBrowser.RATE_WINDOW_TICKS)
                .thenExecute(() -> phone.open(bank + "/approvals"))
                .thenWaitUntil(LuaPacing.paced(() -> phone.page("Waiting for your yes.*/approvals")))
                .thenExecute(() -> request[0] = phone.confirm())
                .thenWaitUntil(LuaPacing.paced(() -> phone.sheet("ready", "To net\n3 emeralds")))
                .thenExecute(() -> phone.cells().answerConfirm(phone.player, phone.id, request[0], true, "", e -> {
                }))
                .thenWaitUntil(LuaPacing.paced(() -> phone.sheet("done", null)))
                // The bank's page of the payment, then the way back to the provider, which switches the plan on.
                .thenIdle(WebBrowser.RATE_WINDOW_TICKS)
                .thenExecute(() -> phone.open(waiting[0]))
                .thenWaitUntil(LuaPacing.paced(() -> {
                    phone.page("Continue");
                    helper.assertTrue(phone.link("/done") != null, "no way back: " + phone.seen());
                }))
                .thenExecute(() -> phone.open(phone.link("/done")))
                .thenWaitUntil(LuaPacing.paced(() -> {
                    phone.page("You are online");
                    helper.assertTrue(phone.cells().signUpPage(phone.player, phone.id).isEmpty(),
                            "still no plan: " + phone.seen());
                }))
                .thenExecute(() -> phone.open("http://" + site + "/"))
                .thenWaitUntil(LuaPacing.paced(() -> phone.page("Welcome to " + site)))
                .thenExecute(() -> {
                    helper.assertTrue(phone.cells().signUpPage(phone.player, phone.id).isEmpty(), "still offered");
                    var plans = Network.engine(helper).router(router);
                    var device = plans.deviceAt(dev.trunkline.core.addr.Ip4.parse(address(phone)));
                    plans.change(device, new Change().name("Day").down(100000).up(100000).bytes(5000000)
                            .ends(System.currentTimeMillis() - 1000));
                    phone.open("http://" + site + "/");
                })
                .thenWaitUntil(LuaPacing.paced(() -> phone.page(NEEDS_PLAN)))
                .thenExecute(() -> {
                    helper.assertTrue(helper.getTick() - phone.asked < 60, "took " + (helper.getTick() - phone.asked));
                    helper.assertTrue(!phone.cells().signUpPage(phone.player, phone.id).isEmpty(), "nothing offered");
                    WebApps.get(level.getServer()).forget(phone.id);
                    phone.player.getInventory().clearContent();
                    phone.player.leave();
                    Network.engine(helper).router(router).setRules(new AccessRules(true, null, List.of()));
                    clearAdded(helper);
                    helper.assertTrue(command(helper, "trunkline demo remove"), "not removed");
                    force(helper, false);
                })
                .thenSucceed();
    }
}
