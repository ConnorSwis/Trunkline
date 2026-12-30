package dev.trunkline.gametest;

import static dev.trunkline.gametest.GameTests.EMPTY_STRUCTURE;

import dev.trunkline.mod.ModContent;
import dev.trunkline.mod.cell.web.NotifyClient;
import dev.trunkline.mod.cell.web.WebApps;
import dev.trunkline.mod.gui.phone.page.AppsAction;
import java.util.ArrayList;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;

/** A web app of a secure site on a computer: installed by a phone's side, which then gets a notice. */
public final class WebAppGameTests {
    private static final BlockPos ROUTER = new BlockPos(3, 2, 2);
    private static final BlockPos PHONE_NIC = new BlockPos(2, 2, 2);
    private static final BlockPos REGISTRY_CABLE = new BlockPos(3, 2, 1);
    private static final BlockPos REGISTRY = new BlockPos(3, 2, 0);
    private static final BlockPos CABLE = new BlockPos(4, 2, 2);
    private static final BlockPos NIC = new BlockPos(5, 2, 2);
    private static final BlockPos COMPUTER = new BlockPos(6, 2, 2);
    private static final BlockPos HERE = new BlockPos(1, 2, 4);
    /** A host of its own, away from the phones and the other tests. */
    private static final int HOST = 9301;

    private static final String SHOP = """
            local ok, problem = pcall(function()
              local net = require('trunkline.net')
              local secure = require('trunkline.secure')
              local registry = require('trunkline.registry')
              local notify = require('trunkline.notify')
              local address
              repeat
                sleep(0.5)
                address = net.localAddress()
              until address
              assert(registry.register('apps.craft'))
              assert(registry.setRecords('apps.craft', { { n = 'apps.craft', t = 'A', a = address, ttl = 60 } }))
              local certificate = assert(secure.newCert('apps.craft'))
              local site = assert(notify.new('/notify', { host = 'apps.craft', name = 'Apps Shop' }))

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
                local response = { status = 200, headers = {}, body = '' }
                function response:setHeader(name, value) self.headers[name] = value end
                function response:send(text) self.body = text end
                local request = { method = method, path = path, body = body, remoteAddress = conn.remoteAddress,
                  secure = true }
                if not site:handle(request, response) then response.status = 404 end
                local head = 'HTTP/1.1 ' .. response.status .. ' X\\r\\nConnection: close\\r\\nContent-Length: '
                  .. #response.body .. '\\r\\n'
                for name, value in pairs(response.headers) do head = head .. name .. ': ' .. value .. '\\r\\n' end
                conn:send(head .. '\\r\\n' .. response.body, 10)
                conn:finish(5)
              end

              local scheduler = net.scheduler(function(err) os.setComputerLabel('E ' .. tostring(err)) end)
              assert(net.serve(443, handle, { scheduler = scheduler, maxClients = 8 }))
              local function story()
                os.setComputerLabel('ready')
                while #site:subscribers() == 0 do sleep(0.5) end
                -- The phone listens for the wake once it has the answer to its subscription.
                sleep(2)
                assert(site:broadcast({ title = 'We are open', path = '/open' }))
                os.setComputerLabel('sent')
              end
              parallel.waitForAll(function() scheduler:run() end, story)
            end)
            if not ok then os.setComputerLabel('E ' .. tostring(problem)) end
            """;

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 4 * LuaPacing.TIMEOUT_TICKS, batch = "cell")
    public void anInstalledAppGetsItsSitesNotices(GameTestHelper helper) {
        var player = Players.join(helper, "app-alice", HERE);
        Devices.place(helper, ROUTER, ModContent.ROUTER, player);
        helper.setBlock(REGISTRY_CABLE, ModContent.COPPER_CABLE);
        Devices.place(helper, REGISTRY, ModContent.REGISTRY_NODE, player);
        helper.setBlock(CABLE, ModContent.COPPER_CABLE);
        helper.setBlock(NIC, ModContent.NETWORK_INTERFACE);
        helper.setBlock(PHONE_NIC, ModContent.NETWORK_INTERFACE);
        TestComputers.boot(helper, COMPUTER, "computer_advanced", SHOP);

        var engine = Network.engine(helper);
        var host = engine.host(HOST);
        host.start();
        engine.attachNic(HOST, "eth0", Network.pos(helper, PHONE_NIC));
        var server = helper.getLevel().getServer();
        var apps = WebApps.get(server);
        var phone = UUID.randomUUID();
        var heard = new ArrayList<String>();
        var client = new NotifyClient(apps, phone, host, (id, appId, app, title) -> heard.add(app + ": " + title));
        helper.onEachTick(() -> client.tick(server.getTickCount()));

        helper.startSequence()
                .thenWaitUntil(LuaPacing.paced(() -> {
                    Network.expectLabel(helper, COMPUTER, "ready");
                    helper.assertTrue(host.interfaces().getFirst().address() != null, "no address");
                }))
                .thenExecute(() -> apps.act(player, phone, host, new AppsAction.Look("https://apps.craft/")))
                .thenWaitUntil(LuaPacing.paced(() -> {
                    var view = apps.view(player, phone, false);
                    helper.assertTrue(view.offer().host().equals("apps.craft"), "offer: " + view);
                }))
                .thenExecute(() -> apps.act(player, phone, host, new AppsAction.Take("apps.craft", true)))
                .thenWaitUntil(LuaPacing.paced(() -> {
                    Network.expectLabel(helper, COMPUTER, "sent");
                    helper.assertTrue(apps.unread(phone) == 1, "unread " + apps.unread(phone));
                    helper.assertTrue(heard.equals(java.util.List.of("Apps Shop: We are open")), "heard " + heard);
                }))
                .thenExecute(() -> {
                    var notice = apps.view(player, phone, true).notices().getFirst();
                    var url = apps.act(player, phone, host, new AppsAction.OpenNotice(notice.key()));
                    helper.assertTrue("https://apps.craft/open".equals(url), "opens " + url);
                    client.close();
                    apps.forget(phone);
                    host.stop();
                    engine.detachNic(HOST, "eth0");
                    Network.clear(helper, COMPUTER);
                })
                .thenSucceed();
    }
}
