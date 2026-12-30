package dev.trunkline.gametest;

import static dev.trunkline.gametest.GameTests.EMPTY_STRUCTURE;

import dev.trunkline.core.security.ComputerRights;
import dev.trunkline.mod.ModContent;
import java.util.Map;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.level.GameType;

/**
 * examples/provider as its README says: isp.lua beside an access router, a customer behind a home router who signs
 * in with the mod's 'line' program, buys a plan, makes a second account and gives the service back.
 */
public final class ProviderGameTests {
    private static final BlockPos ACCESS = new BlockPos(2, 2, 2);
    private static final BlockPos ISP = ACCESS.above();
    private static final BlockPos ISP_NIC = ISP.west();
    private static final BlockPos HOME = new BlockPos(2, 2, 5);
    private static final BlockPos NIC = new BlockPos(4, 2, 5);
    private static final BlockPos CUSTOMER = new BlockPos(5, 2, 5);

    private static final String PROVIDER = """
            local ok, problem = pcall(function()
              local net = require('trunkline.net')
              repeat sleep(0.5) until net.localAddress()
              fs.copy('/rom/trunkline-test/provider', '/pkg/provider')
              -- The settings as shipped.
              fs.copy('/pkg/provider/isp.cfg', '/etc/isp.cfg')
              assert(shell.run('/pkg/provider/isp.lua', 'add', 'sam', 'secretpass'), 'add')
              assert(shell.run('/pkg/provider/isp.lua', 'credit', 'sam', '5'), 'credit')
              os.setComputerLabel('ready')
              assert(shell.run('/pkg/provider/isp.lua'), 'isp.lua stopped')
            end)
            if not ok then os.setComputerLabel('E ' .. tostring(problem)) end
            """;

    private static final String BUYER = """
            local win
            local function text()
              local lines = {}
              for y = 1, select(2, win.getSize()) do lines[y] = (win.getLine(y):gsub('%s+$', '')) end
              return table.concat(lines, '\\n')
            end
            local function shows(needle)
              local deadline = os.clock() + 60
              while not text():find(needle, 1, true) do
                assert(os.clock() < deadline, 'no ' .. needle .. ' in: ' .. text())
                sleep(0.2)
              end
            end
            local function answer(prompt, value)
              shows(prompt)
              if value ~= '' then os.queueEvent('paste', value) sleep(0.2) end
              os.queueEvent('key', keys.enter, false)
              sleep(0.3)
            end
            local function drive(args, script)
              local old = term.current()
              local width = term.getSize()
              win = window.create(old, 1, 1, width, 60, false)
              local ok, err
              parallel.waitForAny(
                function()
                  term.redirect(win)
                  shell.run(table.unpack(args))
                  sleep(60)
                end,
                function() ok, err = pcall(script) end)
              term.redirect(old)
              assert(ok, err)
            end
            local ok, problem = pcall(function()
              local line = require('trunkline.line')
              local function waitState(wanted)
                local deadline = os.clock() + 90
                while true do
                  local state = line.state()
                  if state and state.state == wanted and (wanted ~= 'restricted' or state.portal) then return end
                  assert(os.clock() < deadline, 'line never ' .. wanted .. ': ' .. textutils.serialise(state or {}))
                  sleep(0.5)
                end
              end
              waitState('restricted')
              -- The router looks the sign-in page's address up once in five seconds; the name may be seconds old.
              sleep(6)
              -- The customer is told why, in words.
              assert(line.state().service == 'closed', tostring(line.state().service))
              assert(require('trunkline.ui').why() == 'No service has been bought for this line.')
              drive({ 'line', 'signin' }, function()
                answer('Account (Enter: none)', 'sam')
                answer('Password:', 'secretpass')
                shows('Which one?')
                answer('Number', '2')
                shows('In service: home')
              end)
              waitState('active')
              -- The plan's speeds, as the customer's own computer is told them.
              local state = line.state()
              assert(state.service == 'active' and state.downLimit == 65536 and state.upLimit == 32768,
                textutils.serialise(state))
              drive({ 'line', 'status' }, function()
                answer('Account (Enter: none)', '')
                answer('Password:', 'secretpass')
                shows('In service: home')
              end)
              drive({ 'line', 'release' }, function()
                answer('Account (Enter: none)', '')
                answer('Password:', 'secretpass')
                shows('Released.')
              end)
              waitState('restricted')
              os.setComputerLabel('released')
              -- No money: said, and nothing is switched on.
              drive({ 'line', 'signin' }, function()
                answer('Account (Enter: none)', 'kim')
                answer('Password:', 'kimspassword')
                answer('Make it?', 'y')
                shows('Which one?')
                answer('Number', '2')
                shows('not enough credit')
              end)
              drive({ 'line', 'signin' }, function()
                answer('Account (Enter: none)', '')
                answer('Password:', 'kimspassword')
                shows('Which one?')
                answer('Number', '1')
                shows('In service: free')
              end)
              waitState('active')
              os.setComputerLabel('done')
            end)
            if not ok then
              local file = fs.open('/why', 'w')
              file.write(tostring(problem) .. ' ' .. textutils.serialise(require('trunkline.line').state() or {}))
              file.close()
              os.setComputerLabel('E')
            end
            """;

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 6 * LuaPacing.TIMEOUT_TICKS, batch = "provider_example")
    public void theExampleProviderSellsALine(GameTestHelper helper) {
        var owner = Players.join(helper, "provider-owner", new BlockPos(1, 2, 1));
        owner.setGameMode(GameType.SURVIVAL);
        Devices.place(helper, ACCESS, ModContent.ROUTER, owner);
        Network.service(helper).changeSettings(Network.pos(helper, ACCESS), Map.of("role", "access"));
        for (var cable : new BlockPos[] {ACCESS.west(), ACCESS.east(), ACCESS.south(), ACCESS.south(2)}) {
            helper.setBlock(cable, ModContent.COPPER_CABLE);
        }
        // A computer is its owner's by the interface they placed: the registry and the router compare the two.
        Devices.place(helper, ISP_NIC, ModContent.NETWORK_INTERFACE, owner);
        helper.setBlock(ACCESS.east(2), ModContent.REGISTRY_NODE);
        Devices.place(helper, HOME, ModContent.ROUTER, owner);
        helper.setBlock(HOME.east(), ModContent.COPPER_CABLE);
        helper.setBlock(NIC, ModContent.NETWORK_INTERFACE);
        var engine = Network.engine(helper);
        var id = TestComputers.boot(helper, ISP, "computer_normal", PROVIDER);
        // Allowed on the router's screen, page Computers, as the README says.
        engine.locked(() -> {
            engine.rights().set(engine.deviceId(Network.pos(helper, ACCESS)), id,
                    Set.of(ComputerRights.SETTINGS, ComputerRights.LINES));
            return null;
        });
        var buyer = new int[1];
        helper.startSequence()
                .thenWaitUntil(LuaPacing.paced(() -> helper.assertTrue(
                        TestComputers.read(helper, id, "srv/provider/isp/isp.log").contains("selling on"),
                        "isp.lua is not selling: " + TestComputers.label(helper, ISP))))
                .thenExecute(() -> buyer[0] = TestComputers.boot(helper, CUSTOMER, "computer_normal", BUYER))
                .thenWaitUntil(LuaPacing.paced(() -> {
                    var label = TestComputers.label(helper, CUSTOMER);
                    if (label.equals("E")) throw new AssertionError(TestComputers.read(helper, buyer[0], "why")
                            + " | rules: " + engine.router(Network.pos(helper, ACCESS)).rules()
                            + " | provider: "
                            + TestComputers.read(helper, id, "srv/provider/isp/isp.log"));
                    helper.assertTrue(label.equals("done"), "customer at '" + label + "'; provider log: "
                            + TestComputers.read(helper, id, "srv/provider/isp/isp.log"));
                }))
                .thenExecute(() -> {
                    owner.leave();
                    Network.clear(helper, CUSTOMER, NIC, HOME.east(), HOME, ACCESS.south(2), ACCESS.south(),
                            ACCESS.east(2), ACCESS.east(), ACCESS.west(), ISP_NIC, ISP, ACCESS);
                })
                .thenSucceed();
    }
}
