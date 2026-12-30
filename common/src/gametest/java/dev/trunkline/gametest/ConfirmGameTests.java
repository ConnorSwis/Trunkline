package dev.trunkline.gametest;

import static dev.trunkline.gametest.GameTests.EMPTY_STRUCTURE;

import dev.trunkline.core.engine.NetException;
import dev.trunkline.mod.ModContent;
import dev.trunkline.mod.cell.CellService;
import dev.trunkline.mod.cell.CellphoneItem;
import dev.trunkline.mod.cell.web.WebApps;
import dev.trunkline.mod.gui.phone.page.AppsAction;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Map;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;

/** A cellphone, a registry and a computer which is a secure site: who may confirm what, and once. */
public final class ConfirmGameTests {
    private static final BlockPos ROUTER = new BlockPos(3, 2, 2);
    private static final BlockPos AP = new BlockPos(2, 2, 2);
    private static final BlockPos REGISTRY_CABLE = new BlockPos(3, 2, 1);
    private static final BlockPos REGISTRY = new BlockPos(3, 2, 0);
    private static final BlockPos CABLE = new BlockPos(4, 2, 2);
    private static final BlockPos NIC = new BlockPos(5, 2, 2);
    private static final BlockPos COMPUTER = new BlockPos(6, 2, 2);
    private static final BlockPos HERE = new BlockPos(1, 2, 4);
    private static final String SSID = "confirm-gt";
    private static final String KEY = "sesame-street";
    private static final String SITE = "https://bank.craft/";
    private static final String PAY = "0".repeat(31) + "1";
    private static final String SIGN_IN = "0".repeat(31) + "2";

    /**
     * The site, speaking the protocol itself: a manifest, a page with two links, and each request's text and
     * answer. Its label is the last answer whose signature it could verify.
     */
    private static final String BANK = """
            local ok, problem = pcall(function()
              local net = require('trunkline.net')
              local secure = require('trunkline.secure')
              local registry = require('trunkline.registry')
              local address
              repeat
                sleep(0.5)
                address = net.localAddress()
              until address
              assert(registry.register('bank.craft'))
              assert(registry.setRecords('bank.craft', { { n = 'bank.craft', t = 'A', a = address, ttl = 60 } }))
              local certificate = assert(secure.newCert('bank.craft'))
              local crypto = trunkline.crypto
              local texts = { ['PAYID'] = 'Pay 25 to shop.craft', ['SIGNID'] = 'Sign in from a new computer' }
              local expires = {}

              local function answer(method, path, body)
                if path == '/.well-known/trunkline-app.json' then
                  return 'application/json', textutils.serialiseJSON({ manifest = 1, name = 'The Bank',
                    version = '1', start = '/', permissions = {} })
                end
                local id = path:match('^/%.trunkline/confirm/(%x+)$')
                if not id then
                  return 'text/html', '<title>The Bank</title><p><a href="trunkline:confirm?id=PAYID">Pay</a></p>'
                    .. '<p><a href="trunkline:confirm?id=SIGNID">Sign in</a></p>'
                end
                local reply = { ok = false, code = 'invalid' }
                if method == 'GET' and texts[id] then
                  expires[id] = os.epoch('utc') + 300000
                  reply = { ok = true, v = 1, id = id, text = texts[id], expires = expires[id] }
                elseif method == 'POST' then
                  local said = textutils.unserialiseJSON(body)
                  local signed = table.concat({ 'trunkline-confirm-v1', 'bank.craft', id, said.answer,
                    string.format('%.0f', expires[id]), texts[id] }, '\\n')
                  if crypto.ed25519Verify(crypto.fromHex(said.key), signed, crypto.fromHex(said.sig)) then
                    os.setComputerLabel(said.answer .. ' ' .. id:sub(-1))
                    reply = { ok = true }
                  else
                    reply = { ok = false, code = 'bad_signature' }
                  end
                end
                return 'application/json', textutils.serialiseJSON(reply)
              end

              local function handle(conn)
                if not secure.wrapServer(conn, certificate) then return end
                local method, path = (conn:readLine(10) or ''):match('^(%u+) (%S+)')
                if not method then return end
                local length = 0
                while true do
                  local header = conn:readLine(10)
                  if not header or header == '' then break end
                  length = tonumber(header:lower():match('^content%-length: *(%d+)')) or length
                end
                local body = length > 0 and conn:readExactly(length, 10) or ''
                local kind, text = answer(method, path, body)
                conn:send('HTTP/1.1 200 X\\r\\nConnection: close\\r\\nContent-Type: ' .. kind
                  .. '\\r\\nContent-Length: ' .. #text .. '\\r\\n\\r\\n' .. text, 10)
                conn:finish(5)
              end

              local scheduler = net.scheduler(function(err) os.setComputerLabel('E ' .. tostring(err)) end)
              assert(net.serve(443, handle, { scheduler = scheduler, maxClients = 8 }))
              os.setComputerLabel('ready')
              scheduler:run()
            end)
            if not ok then os.setComputerLabel('E ' .. tostring(problem)) end
            """.replace("PAYID", PAY).replace("SIGNID", SIGN_IN);

    private static CellService cells(GameTestHelper helper) {
        var service = CellService.current();
        helper.assertTrue(service != null, "no cellphone service");
        return service;
    }

    private static void refused(GameTestHelper helper, String code, Runnable action) {
        try {
            action.run();
        } catch (NetException e) {
            helper.assertTrue(e.code.equals(code), "refused with " + e.code + ", not " + code);
            return;
        }
        helper.fail("not refused: " + code);
    }

    private static void question(GameTestHelper helper, ServerPlayer player, UUID id, String state) {
        var asked = cells(helper).question(player, id);
        helper.assertTrue(asked.state().equals(state), "question: " + asked.state() + " " + asked.code());
    }

    private static void shown(GameTestHelper helper, ServerPlayer player, UUID id) {
        var web = cells(helper).web(player, id);
        helper.assertTrue(!web.loading() && web.page() != null && web.page().error() == null
                && "The Bank".equals(web.page().title()), "page: "
                        + (web.page() == null ? "none" : web.page().error()));
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 4 * LuaPacing.TIMEOUT_TICKS, batch = "cell")
    public void onlyTheHolderConfirmsAndOnlyOnce(GameTestHelper helper) {
        var alice = Players.join(helper, "ask-alice", HERE);
        var bob = Players.join(helper, "ask-bob", HERE);
        Devices.place(helper, ROUTER, ModContent.ROUTER, alice);
        Devices.place(helper, AP, ModContent.ACCESS_POINT, alice);
        helper.setBlock(REGISTRY_CABLE, ModContent.COPPER_CABLE);
        Devices.place(helper, REGISTRY, ModContent.REGISTRY_NODE, alice);
        helper.setBlock(CABLE, ModContent.COPPER_CABLE);
        helper.setBlock(NIC, ModContent.NETWORK_INTERFACE);
        Network.service(helper).changeSettings(Network.pos(helper, AP),
                Map.of("ssid", SSID, "key", KEY, "range", "20"));
        TestComputers.boot(helper, COMPUTER, "computer_advanced", BANK);

        var mine = new ItemStack(ModContent.CELLPHONE);
        alice.getInventory().setItem(0, mine);
        var id = new UUID[1];
        var key = new byte[1][];
        var told = new ArrayList<String>();
        var apps = WebApps.get(helper.getLevel().getServer());

        helper.startSequence()
                .thenWaitUntil(LuaPacing.paced(() -> {
                    Network.expectLabel(helper, COMPUTER, "ready");
                    helper.assertTrue(CellphoneItem.id(mine) != null, "no id");
                }))
                .thenExecute(() -> {
                    id[0] = CellphoneItem.id(mine);
                    cells(helper).join(alice, id[0], SSID, KEY);
                })
                .thenWaitUntil(LuaPacing.paced(() -> {
                    try {
                        var state = cells(helper).state(alice, id[0]);
                        helper.assertTrue(state.online() && state.address() != null, "offline: " + state);
                    } catch (NetException e) {
                        helper.fail(e.code);
                    }
                }))
                .thenExecute(() -> cells(helper).navigate(alice, id[0], SITE))
                .thenWaitUntil(LuaPacing.paced(() -> shown(helper, alice, id[0])))
                .thenExecute(() -> {
                    refused(helper, "not_installed", () -> cells(helper).openConfirm(alice, id[0], SITE, PAY));
                    cells(helper).apps(alice, id[0], new AppsAction.Look(SITE));
                })
                .thenWaitUntil(LuaPacing.paced(() -> helper.assertTrue(
                        apps.view(alice, id[0], false).offer().host().equals("bank.craft"), "no offer")))
                .thenExecute(() -> {
                    cells(helper).apps(alice, id[0], new AppsAction.Take("bank.craft", false));
                    refused(helper, "not_held", () -> cells(helper).openConfirm(bob, id[0], SITE, PAY));
                    refused(helper, "page_changed",
                            () -> cells(helper).openConfirm(alice, id[0], SITE, "f".repeat(32)));
                    cells(helper).openConfirm(alice, id[0], SITE, PAY);
                })
                .thenWaitUntil(LuaPacing.paced(() -> question(helper, alice, id[0], "ready")))
                .thenExecute(() -> {
                    var asked = cells(helper).question(alice, id[0]);
                    helper.assertTrue(asked.host().equals("bank.craft") && asked.name().equals("The Bank")
                            && asked.text().equals("Pay 25 to shop.craft"), "asked: " + asked);
                    refused(helper, "not_held", () -> cells(helper).question(bob, id[0]));
                    refused(helper, "not_held",
                            () -> cells(helper).answerConfirm(bob, id[0], PAY, true, "", told::add));
                    cells(helper).setPin(alice, id[0], "", "4821", told::add);
                })
                // With a PIN set, a yes needs it; it is checked off the server thread.
                .thenWaitUntil(() -> helper.assertTrue(told.size() == 1 && told.getFirst() == null, "set: " + told))
                .thenExecute(() -> {
                    refused(helper, "pin_needed",
                            () -> cells(helper).answerConfirm(alice, id[0], PAY, true, "", told::add));
                    helper.assertTrue(cells(helper).answerConfirm(alice, id[0], PAY, true, "0000", told::add),
                            "checked later");
                })
                .thenWaitUntil(() -> helper.assertTrue(told.size() == 2 && "pin_wrong".equals(told.get(1)),
                        "wrong PIN: " + told))
                .thenExecute(() -> {
                    question(helper, alice, id[0], "ready");
                    Network.expectLabel(helper, COMPUTER, "ready");
                    cells(helper).answerConfirm(alice, id[0], PAY, true, "4821", told::add);
                })
                .thenWaitUntil(() -> helper.assertTrue(told.size() == 3 && told.get(2) == null, "right PIN: " + told))
                .thenWaitUntil(LuaPacing.paced(() -> {
                    Network.expectLabel(helper, COMPUTER, "yes 1");
                    question(helper, alice, id[0], "done");
                }))
                .thenExecute(() -> {
                    refused(helper, "answered",
                            () -> cells(helper).answerConfirm(alice, id[0], PAY, false, "", told::add));
                    cells(helper).navigate(alice, id[0], SITE);
                })
                // The phone changes hands with a question open: the old holder cannot answer it any more.
                .thenWaitUntil(LuaPacing.paced(() -> shown(helper, alice, id[0])))
                .thenExecute(() -> cells(helper).openConfirm(alice, id[0], SITE, SIGN_IN))
                .thenWaitUntil(LuaPacing.paced(() -> question(helper, alice, id[0], "ready")))
                .thenExecute(() -> {
                    bob.getInventory().setItem(0, mine);
                    alice.getInventory().setItem(0, ItemStack.EMPTY);
                })
                .thenWaitUntil(LuaPacing.paced(() -> {
                    try {
                        var state = cells(helper).state(bob, id[0]);
                        helper.assertTrue(state.online() && state.address() != null, "offline: " + state);
                    } catch (NetException e) {
                        helper.fail(e.code);
                    }
                }))
                .thenExecute(() -> cells(helper).navigate(bob, id[0], SITE))
                .thenWaitUntil(LuaPacing.paced(() -> shown(helper, bob, id[0])))
                .thenExecute(() -> cells(helper).openConfirm(bob, id[0], SITE, SIGN_IN))
                .thenWaitUntil(LuaPacing.paced(() -> question(helper, bob, id[0], "ready")))
                .thenExecute(() -> {
                    refused(helper, "not_held",
                            () -> cells(helper).answerConfirm(alice, id[0], SIGN_IN, true, "4821", told::add));
                    // Cancel needs no PIN.
                    helper.assertTrue(!cells(helper).answerConfirm(bob, id[0], SIGN_IN, false, "", told::add),
                            "at once");
                })
                .thenWaitUntil(LuaPacing.paced(() -> Network.expectLabel(helper, COMPUTER, "no 2")))
                // Reset: for a forgotten PIN. It takes the PIN together with every app's key.
                .thenExecute(() -> {
                    var app = apps.installed(id[0], "bank.craft").id();
                    key[0] = apps.key(id[0], app);
                    helper.assertTrue(cells(helper).hasPin(bob, id[0]), "the PIN stays with the phone");
                    refused(helper, "not_held", () -> cells(helper).resetPin(alice, id[0]));
                    cells(helper).resetPin(bob, id[0]);
                    helper.assertTrue(!cells(helper).hasPin(bob, id[0]), "the PIN is gone");
                    helper.assertTrue(!Arrays.equals(key[0], apps.key(id[0], app)), "the key is as before");
                    apps.forget(id[0]);
                })
                .thenSucceed();
    }
}
