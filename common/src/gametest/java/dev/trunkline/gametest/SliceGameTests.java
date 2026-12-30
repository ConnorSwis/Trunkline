package dev.trunkline.gametest;

import static dev.trunkline.gametest.GameTests.EMPTY_STRUCTURE;

import dev.trunkline.core.graph.NodePos;
import dev.trunkline.core.host.InterfaceInfo;
import dev.trunkline.mod.ModContent;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The vertical slice: two advanced computers on two router LANs joined by a fibre backbone, a registry node, and
 * the shipped programs (webd, domain, browser) on top, with rednet running beside it over wireless modems.
 *
 * <p>Layout (y=2 unless said):
 * <pre>
 *   z=1  computer A, interface, cable, router 1
 *   z=2..4                             fibre backbone under router 1
 *   z=5                                router 2, cable (registry node above), interface, computer B
 * </pre>
 */
public final class SliceGameTests {
    private static final Logger LOG = LoggerFactory.getLogger("trunkline-slice");

    /** Runs a shipped program in a window and returns what is left on its screen. */
    private static final String RUN = """
            local function screenText(win)
              local _, height = win.getSize()
              local lines = {}
              for y = 1, height do lines[y] = (win.getLine(y):gsub('%s+$', '')) end
              return table.concat(lines, '\\n')
            end
            local function save(path, text)
              local file = fs.open(path, 'w')
              file.write(text)
              file.close()
            end
            local function run(...)
              local old = term.current()
              local width, height = term.getSize()
              local win = window.create(old, 1, 1, width, height, true)
              term.redirect(win)
              local ok, err = pcall(shell.run, ...)
              term.redirect(old)
              assert(ok, err)
              return screenText(win)
            end
            """;

    private static final String SERVER = """
            local ok, err = pcall(function()
              rednet.open('top')
              local address
              repeat
                sleep(0.5)
                local eth = trunkline.interfaces().eth0
                address = eth and eth.address
              until address
              run('webd', 'init')
              save('/www/index.html', '<title>Slice</title><h1>SLICE-OK</h1><p>Served by webd.</p>')
              local out
              repeat
                sleep(1)
                out = run('domain', 'register', NAME)
                save('/register.txt', out)
              until out:find('Registered')
              out = run('domain', 'set', NAME, '@', 'A', address)
              save('/publish.txt', out)
              assert(out:find('Published'), 'not published')
              os.setComputerLabel('up ' .. address)
              parallel.waitForAll(
                function() shell.run('webd') end,
                function()
                  while true do
                    local id, message = rednet.receive('slice-' .. NAME)
                    rednet.send(id, 'world:' .. message, 'slice-reply-' .. NAME)
                  end
                end)
              error('webd stopped')
            end)
            if not ok then os.setComputerLabel('E ' .. tostring(err)) end
            """;

    /** Fetches the page with the browser again and again; the label is "attempt result rednet". */
    private static final String CLIENT = """
            rednet.open('top')
            local attempt = 0
            while true do
              attempt = attempt + 1
              local old = term.current()
              local width, height = term.getSize()
              local win = window.create(old, 1, 1, width, height, true)
              term.redirect(win)
              local result
              parallel.waitForAny(
                function() shell.run('browser', NAME) end,
                function()
                  while not result do
                    sleep(0.2)
                    local text = screenText(win)
                    result = text:find('SLICE%-OK') and 'ok' or text:match('Code: ([%w_]+)')
                    if result then save('/screen-' .. result .. '.txt', text) end
                  end
                  os.queueEvent('char', 'q')
                  while true do sleep(1) end
                end)
              term.redirect(old)
              local message = 'hello' .. attempt
              rednet.broadcast(message, 'slice-' .. NAME)
              local _, reply = rednet.receive('slice-reply-' .. NAME, 3)
              os.setComputerLabel(attempt .. ' ' .. tostring(result) .. ' ' .. (reply == 'world:' .. message and 'r' or 'x'))
              sleep(1)
            end
            """;

    private record Report(int attempt, String result, String rednet) {
    }

    private static Report report(GameTestHelper helper, BlockPos computer) {
        var label = TestComputers.label(helper, computer);
        var parts = label.split(" ");
        helper.assertTrue(parts.length == 3 && parts[0].matches("\\d+"), "client says '" + label + "'");
        return new Report(Integer.parseInt(parts[0]), parts[1], parts[2]);
    }

    private static void modem(GameTestHelper helper, BlockPos pos) {
        var block = BuiltInRegistries.BLOCK.get(ResourceLocation.parse("computercraft:wireless_modem_normal"));
        // A modem faces the block it is attached to.
        helper.setBlock(pos, block.defaultBlockState().setValue(BlockStateProperties.FACING, Direction.DOWN));
    }

    private static InterfaceInfo eth0(GameTestHelper helper, int computerId) {
        return Network.engine(helper).host(computerId).interfaces().stream()
                .filter(i -> i.name().equals("eth0")).findFirst().orElse(null);
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 4 * LuaPacing.TIMEOUT_TICKS)
    public void websiteByNameAcrossTwoRoutedNetworks(GameTestHelper helper) {
        var serverPos = new BlockPos(0, 2, 1);
        var serverModem = serverPos.above();
        var serverNic = new BlockPos(1, 2, 1);
        var serverCable = new BlockPos(2, 2, 1);
        var routerA = new BlockPos(3, 2, 1);
        var backbone = new BlockPos[] { new BlockPos(3, 2, 2), new BlockPos(3, 2, 3), new BlockPos(3, 2, 4) };
        var routerB = new BlockPos(3, 2, 5);
        var clientCable = new BlockPos(4, 2, 5);
        var registry = clientCable.above();
        var clientNic = new BlockPos(5, 2, 5);
        var clientPos = new BlockPos(6, 2, 5);
        var clientModem = clientPos.above();

        helper.setBlock(routerA, ModContent.ROUTER);
        helper.setBlock(routerB, ModContent.ROUTER);
        Devices.plainRouter(helper, routerA);
        Devices.plainRouter(helper, routerB);
        for (var cable : backbone) helper.setBlock(cable, ModContent.FIBER_CABLE);
        helper.setBlock(serverCable, ModContent.COPPER_CABLE);
        helper.setBlock(clientCable, ModContent.COPPER_CABLE);
        helper.setBlock(registry, ModContent.REGISTRY_NODE);
        helper.setBlock(serverNic, ModContent.NETWORK_INTERFACE);
        helper.setBlock(clientNic, ModContent.NETWORK_INTERFACE);

        // The registry survives in the test world, so every run needs a name of its own.
        var name = "slice" + Long.toUnsignedString(System.nanoTime(), 36) + ".craft";
        var prelude = "local NAME = '" + name + "'\n" + RUN;
        int server = TestComputers.boot(helper, serverPos, "computer_advanced", prelude + SERVER);
        modem(helper, serverModem);

        var client = new int[1];
        var last = new int[1];
        var serverAddress = new String[1];
        helper.startSequence()
                .thenWaitUntil(LuaPacing.paced(() -> {
                    var label = TestComputers.label(helper, serverPos);
                    helper.assertTrue(label.startsWith("up "), "server says '" + label + "': "
                            + TestComputers.read(helper, server, "register.txt"));
                    serverAddress[0] = label.substring(3);
                }))
                .thenExecute(() -> {
                    client[0] = TestComputers.boot(helper, clientPos, "computer_advanced", prelude + CLIENT);
                    modem(helper, clientModem);
                })
                .thenWaitUntil(LuaPacing.paced(() -> {
                    var report = report(helper, clientPos);
                    helper.assertTrue(report.result().equals("ok") && report.rednet().equals("r"),
                            "client: " + report);
                    last[0] = report.attempt();
                }))
                .thenExecute(() -> {
                    var a = eth0(helper, server);
                    var b = eth0(helper, client[0]);
                    helper.assertTrue(a.address() != null && b.address() != null, "no addresses");
                    var lanA = a.address().address().toString();
                    var lanB = b.address().address().toString();
                    helper.assertTrue(lanA.equals(serverAddress[0]), "server address " + lanA);
                    helper.assertTrue(!lanA.substring(0, lanA.lastIndexOf('.'))
                            .equals(lanB.substring(0, lanB.lastIndexOf('.'))), "one subnet: " + lanA + " " + lanB);
                    var router = Network.engine(helper).router(Network.pos(helper, routerB));
                    helper.assertTrue(router.neighbours().size() == 1, "neighbours " + router.neighbours());
                    LOG.info("slice: server {} client {} name {}", lanA, lanB, name);
                    LOG.info("slice: router B routes {}", router.routes());
                    LOG.info("slice: browser screen\n{}", TestComputers.read(helper, client[0], "screen-ok.txt"));
                    helper.destroyBlock(backbone[1]);
                })
                .thenWaitUntil(LuaPacing.paced(() -> {
                    var report = report(helper, clientPos);
                    // The attempt in progress when the cable broke does not count.
                    helper.assertTrue(report.attempt() > last[0] + 1, "waiting for a fresh attempt: " + report);
                    helper.assertTrue(report.result().equals("no_route") || report.result().equals("unreachable")
                            || report.result().equals("timeout"), "with no backbone: " + report);
                    helper.assertTrue(report.rednet().equals("r"), "rednet stopped: " + report);
                    last[0] = report.attempt();
                    LOG.info("slice: broken backbone {}\n{}", report,
                            TestComputers.read(helper, client[0], "screen-" + report.result() + ".txt"));
                }))
                .thenExecute(() -> helper.setBlock(backbone[1], ModContent.FIBER_CABLE))
                .thenWaitUntil(LuaPacing.paced(() -> {
                    var report = report(helper, clientPos);
                    helper.assertTrue(report.attempt() > last[0] && report.result().equals("ok")
                            && report.rednet().equals("r"), "after repair: " + report);
                    LOG.info("slice: repaired {}", report);
                }))
                .thenExecute(() -> {
                    Network.clear(helper, serverModem, clientModem, serverPos, clientPos, serverNic, clientNic,
                            serverCable, registry, clientCable, routerA, routerB);
                    Network.clear(helper, backbone);
                })
                .thenSucceed();
    }
}
