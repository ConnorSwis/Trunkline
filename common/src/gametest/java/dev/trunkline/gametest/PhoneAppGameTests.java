package dev.trunkline.gametest;

import static dev.trunkline.gametest.GameTests.EMPTY_STRUCTURE;

import dev.trunkline.core.engine.NetException;
import dev.trunkline.mod.ModContent;
import dev.trunkline.mod.cell.CellService;
import dev.trunkline.mod.cell.CellphoneItem;
import dev.trunkline.mod.cell.PhoneData;
import dev.trunkline.mod.cell.web.PhoneTools;
import dev.trunkline.mod.cell.web.WebApps;
import dev.trunkline.mod.gui.phone.page.AppsAction;
import java.util.Map;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.item.ItemStack;

/**
 * A player's phone with an installed app of a secure site: its screens filled in, a tap which sends a text, a
 * permission switched off while the page is open, and the kept page without a signal.
 */
public final class PhoneAppGameTests {
    private static final BlockPos ROUTER = new BlockPos(3, 2, 2);
    private static final BlockPos AP = new BlockPos(2, 2, 2);
    private static final BlockPos REGISTRY_CABLE = new BlockPos(3, 2, 1);
    private static final BlockPos REGISTRY = new BlockPos(3, 2, 0);
    private static final BlockPos CABLE = new BlockPos(4, 2, 2);
    private static final BlockPos NIC = new BlockPos(5, 2, 2);
    private static final BlockPos COMPUTER = new BlockPos(6, 2, 2);
    private static final BlockPos HERE = new BlockPos(1, 2, 4);
    private static final BlockPos NOWHERE = new BlockPos(3, 2, 300);
    private static final String SSID = "apps-gt";
    private static final String KEY = "open-sesame";
    private static final String START = "https://tools.craft/";

    private static final String SITE = """
            local ok, problem = pcall(function()
              local net = require('trunkline.net')
              local secure = require('trunkline.secure')
              local registry = require('trunkline.registry')
              local address
              repeat
                sleep(0.5)
                address = net.localAddress()
              until address
              assert(registry.register('tools.craft'))
              assert(registry.setRecords('tools.craft', { { n = 'tools.craft', t = 'A', a = address, ttl = 60 } }))
              local certificate = assert(secure.newCert('tools.craft'))
              local manifest = '{"manifest":1,"name":"Tools","permissions":["texts","contacts"]}'
              local page = '<title>Tools</title><section id=a><a href="#b">More</a><phone-list of=contacts>'
                .. '<p>{name}</p><a href="sms:{number}?body=hi">Text</a></phone-list></section>'
                .. '<section id=b>second screen</section>'
                .. '<section id=t>to {peer_name}<phone-list of=messages peer="{peer}">{text}</phone-list></section>'

              local function handle(conn)
                if not secure.wrapServer(conn, certificate) then return end
                local path = (conn:readLine(10) or ''):match('^%u+ (%S+)')
                if not path then return end
                repeat
                  local header = conn:readLine(10)
                until not header or header == ''
                local body, kind = page, 'text/html'
                if path == '/.well-known/trunkline-app.json' then body, kind = manifest, 'application/json' end
                conn:send('HTTP/1.1 200 OK\\r\\nConnection: close\\r\\nContent-Type: ' .. kind
                  .. '\\r\\nContent-Length: ' .. #body .. '\\r\\n\\r\\n' .. body, 10)
                conn:finish(5)
              end

              local scheduler = net.scheduler(function(err) os.setComputerLabel('E ' .. tostring(err)) end)
              assert(net.serve(443, handle, { scheduler = scheduler, maxClients = 8 }))
              os.setComputerLabel('ready')
              scheduler:run()
            end)
            if not ok then os.setComputerLabel('E ' .. tostring(problem)) end
            """;

    private static CellService cells() {
        return CellService.current();
    }

    private static String text(CellService.Web web) {
        var out = new StringBuilder();
        if (web.page() != null) {
            web.page().blocks().forEach(b -> b.spans().forEach(s -> out.append(s.text()).append(' ')));
        }
        return out.toString();
    }

    private static void shows(GameTestHelper helper, net.minecraft.server.level.ServerPlayer player, UUID phone,
            String expected) {
        var web = cells().web(player, phone);
        helper.assertTrue(!web.loading() && text(web).contains(expected), "page: loading=" + web.loading() + " "
                + (web.page() == null ? "none" : web.page().error() + " " + text(web)));
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 4 * LuaPacing.TIMEOUT_TICKS, batch = "phone_apps")
    public void anInstalledAppUsesThePhoneOnlyAsAllowed(GameTestHelper helper) {
        var player = Players.join(helper, "tools-alice", HERE);
        Devices.place(helper, ROUTER, ModContent.ROUTER, player);
        Devices.place(helper, AP, ModContent.ACCESS_POINT, player);
        helper.setBlock(REGISTRY_CABLE, ModContent.COPPER_CABLE);
        Devices.place(helper, REGISTRY, ModContent.REGISTRY_NODE, player);
        helper.setBlock(CABLE, ModContent.COPPER_CABLE);
        helper.setBlock(NIC, ModContent.NETWORK_INTERFACE);
        Network.service(helper).changeSettings(Network.pos(helper, AP),
                Map.of("ssid", SSID, "key", KEY, "range", "20"));
        TestComputers.boot(helper, COMPUTER, "computer_advanced", SITE);
        var item = new ItemStack(ModContent.CELLPHONE);
        player.getInventory().setItem(0, item);
        // A second phone, to send a text which the first has not read.
        var other = Players.join(helper, "tools-bob", HERE);
        var theirs = new ItemStack(ModContent.CELLPHONE);
        other.getInventory().setItem(0, theirs);
        var phone = new UUID[1];
        var server = helper.getLevel().getServer();

        helper.startSequence()
                .thenWaitUntil(LuaPacing.paced(() -> {
                    Network.expectLabel(helper, COMPUTER, "ready");
                    helper.assertTrue(CellphoneItem.id(item) != null && CellphoneItem.id(theirs) != null, "no id");
                }))
                .thenExecute(() -> {
                    phone[0] = CellphoneItem.id(item);
                    cells().join(player, phone[0], SSID, KEY);
                    cells().join(other, CellphoneItem.id(theirs), SSID, KEY);
                    cells().saveContact(player, phone[0], new PhoneData.Contact(0, "Ann Example", "101", ""));
                })
                .thenWaitUntil(LuaPacing.paced(() -> helper.assertTrue(cells().state(player, phone[0]).online()
                        && cells().state(other, CellphoneItem.id(theirs)).online(), "not online")))
                .thenExecute(() -> cells().navigate(player, phone[0], START))
                // Not installed yet: nothing of the phone is filled in.
                .thenWaitUntil(LuaPacing.paced(() -> shows(helper, player, phone[0], "Install this app")))
                .thenExecute(() -> {
                    helper.assertTrue(!text(cells().web(player, phone[0])).contains("Ann Example"), "filled");
                    cells().apps(player, phone[0], new AppsAction.Look(START));
                })
                .thenWaitUntil(LuaPacing.paced(() -> {
                    var offer = WebApps.get(server).view(player, phone[0], false).offer();
                    helper.assertTrue(offer.host().equals("tools.craft"), "offer: " + offer);
                }))
                .thenExecute(() -> {
                    cells().apps(player, phone[0], new AppsAction.Take("tools.craft", false));
                    var app = WebApps.get(server).view(player, phone[0], false).apps().getFirst();
                    cells().apps(player, phone[0], new AppsAction.Open(app.id()));
                })
                .thenWaitUntil(LuaPacing.paced(() -> shows(helper, player, phone[0], "Ann Example")))
                .thenExecute(() -> {
                    var web = cells().web(player, phone[0]);
                    helper.assertTrue(web.allowed() == (PhoneTools.TEXTS | PhoneTools.CONTACTS),
                            "allowed " + web.allowed());
                    cells().appScreen(player, phone[0], "b");
                    shows(helper, player, phone[0], "second screen");
                    cells().back(player, phone[0]);
                    shows(helper, player, phone[0], "Ann Example");
                    cells().appAct(player, phone[0], "sms:101?body=hi", Map.of());
                    var sent = cells().messages(player, phone[0]);
                    helper.assertTrue(sent.size() == 1 && sent.getFirst().text().equals("hi"), "sent: " + sent);
                    // This phone has no number: the text is kept as not sent, and says why.
                    helper.assertTrue(sent.getFirst().state() == PhoneData.Delivery.FAILED
                            && sent.getFirst().error().equals("no_number"), "without a number: " + sent);
                    // Switched off with the page still open.
                    var app = WebApps.get(server).view(player, phone[0], false).apps().getFirst();
                    cells().apps(player, phone[0], new AppsAction.Allow(app.id(), PhoneTools.TEXTS, false));
                    try {
                        cells().appAct(player, phone[0], "sms:101?body=again", Map.of());
                        helper.fail("sent without the permission");
                    } catch (NetException e) {
                        helper.assertTrue(e.code.equals("denied"), e.code);
                    }
                    helper.assertTrue(cells().messages(player, phone[0]).size() == 1, "sent twice");
                })
                .thenExecute(() -> cells().send(other, CellphoneItem.id(theirs),
                        "ip:" + cells().state(player, phone[0]).address(), "unread one"))
                .thenWaitUntil(LuaPacing.paced(() -> helper.assertTrue(
                        cells().state(player, phone[0]).unread() == 1, "no text came")))
                .thenExecute(() -> {
                    var peer = cells().messages(player, phone[0]).getLast().peer();
                    var app = WebApps.get(server).view(player, phone[0], false).apps().getFirst();
                    cells().appScreen(player, phone[0], "t?peer="
                            + java.net.URLEncoder.encode(peer, java.nio.charset.StandardCharsets.UTF_8));
                    // Drawn without the permission: nothing is read.
                    cells().shownWeb(player, phone[0]);
                    helper.assertTrue(cells().state(player, phone[0]).unread() == 1, "read without permission");
                    cells().apps(player, phone[0], new AppsAction.Allow(app.id(), PhoneTools.TEXTS, true));
                    // Asked about, not drawn: nothing is read.
                    shows(helper, player, phone[0], "unread one");
                    helper.assertTrue(cells().state(player, phone[0]).unread() == 1, "read without being drawn");
                    cells().shownWeb(player, phone[0]);
                    helper.assertTrue(cells().state(player, phone[0]).unread() == 0, "still unread");
                    cells().apps(player, phone[0], new AppsAction.Allow(app.id(), PhoneTools.TEXTS, false));
                })
                // The start page is kept, and opens without a signal.
                .thenWaitUntil(LuaPacing.paced(() -> helper.assertTrue(
                        WebApps.get(server).kept(phone[0], START) != null, "not kept")))
                .thenExecute(() -> {
                    cells().startPage(player, phone[0]);
                    player.standAt(helper, NOWHERE);
                })
                .thenWaitUntil(LuaPacing.paced(() -> helper.assertTrue(!cells().state(player, phone[0]).online(),
                        "still online")))
                .thenExecute(() -> {
                    var app = WebApps.get(server).view(player, phone[0], false).apps().getFirst();
                    cells().apps(player, phone[0], new AppsAction.Open(app.id()));
                    // The app comes back where it was left.
                    cells().appScreen(player, phone[0], "a");
                    shows(helper, player, phone[0], "Ann Example");
                    player.getInventory().clearContent();
                    player.leave();
                    other.getInventory().clearContent();
                    other.leave();
                    Network.clear(helper, ROUTER, AP, REGISTRY_CABLE, REGISTRY, CABLE, NIC, COMPUTER);
                })
                .thenSucceed();
    }
}
