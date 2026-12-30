package dev.trunkline.gametest;

import static dev.trunkline.gametest.GameTests.EMPTY_STRUCTURE;

import dev.trunkline.mod.ModContent;
import java.nio.charset.StandardCharsets;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The administration programs in game, with the mod's own ROM: netadmin (examples/netadmin) managing a real router peripheral, the
 * browser on a real monitor, and a service which comes back after the computer reboots.
 */
public final class AdminGameTests {
    private static final Logger LOG = LoggerFactory.getLogger("trunkline-admin");

    private static final String PROGRAM = """
            local function listening(port)
              for _, socket in ipairs(trunkline.sockets()) do
                if socket.state == 'listening' and socket.localPort == port then return true end
              end
              return false
            end
            local function waitUntil(what, check)
              local deadline = os.clock() + 60
              while not check() do
                if os.clock() > deadline then error('gave up: ' .. what, 0) end
                sleep(0.2)
              end
            end
            local function text(win)
              local lines = {}
              for y = 1, select(2, win.getSize()) do lines[y] = win.getLine(y) end
              return table.concat(lines, '\\n')
            end
            local function shows(win, needle)
              waitUntil(needle .. ' in ' .. text(win), function() return text(win):find(needle, 1, true) end)
            end
            local function send(...)
              os.queueEvent(...)
              sleep(0.3)
            end
            local function answer(win, prompt, value)
              shows(win, prompt)
              if value ~= '' then send('paste', value) end
              send('key', keys.enter, false)
            end
            local function drive(args, script)
              local old = term.current()
              local width, height = term.getSize()
              local win = window.create(old, 1, 1, width, height, true)
              local ok, err
              parallel.waitForAny(
                function()
                  term.redirect(win)
                  shell.run(table.unpack(args))
                  sleep(2)
                end,
                function() ok, err = pcall(script, win) end)
              term.redirect(old)
              assert(ok, err)
            end

            local ok, err = pcall(function()
              if fs.exists('/rebooted') then
                local service = require('trunkline.service')
                waitUntil('webd after the reboot', function()
                  local webd = service.status().services.webd
                  return listening(80) and webd and webd.state == 'running'
                end)
                assert(not fs.exists('/startup'), 'a startup file was created')
                os.setComputerLabel('recovered')
                return
              end
              waitUntil('an address', function() return require('trunkline.net').localAddress() end)

              -- netadmin is a package (examples/netadmin), not part of the jar: installed as its README says.
              if not fs.exists('/pkg/netadmin') then fs.copy('/rom/trunkline-test/netadmin', '/pkg/netadmin') end
              drive({ '/pkg/netadmin/netadmin.lua' }, function(win)
                shows(win, '8 Diagnose')
                send('char', '4')
                shows(win, 'Router (locked')
                send('char', 'u')
                answer(win, 'Password:', 'sekrit')
                shows(win, 'Done.')
                shows(win, 'Router (unlocked)')
                send('char', 'a')
                answer(win, 'allow or deny', 'deny')
                answer(win, 'stream datagram', 'stream')
                answer(win, 'from net/len', '')
                answer(win, 'to net/len', '')
                answer(win, 'port (blank', '23')
                answer(win, 'position', '')
                shows(win, '1 deny stream port 23')
                send('char', 'q')
              end)
              os.setComputerLabel('firewall')

              local real = peripheral.wrap('top')
              real.setTextScale(0.5)
              local mirror = window.create(real, 1, 1, real.getSize())
              mirror.setTextScale = real.setTextScale
              local wrap = peripheral.wrap
              peripheral.wrap = function(name)
                if name == 'top' then return mirror end
                return wrap(name)
              end
              drive({ 'browser', '--monitor', 'top', '--scale', '0.5' }, function()
                shows(mirror, 'Trunkline')
                shows(mirror, '[^][v]')
                local function touch(needle)
                  for _ = 1, 20 do
                    for y = 1, select(2, mirror.getSize()) do
                      local x = mirror.getLine(y):find(needle, 1, true)
                      if x then return send('monitor_touch', 'top', x, y) end
                    end
                    local width, height = mirror.getSize()
                    send('monitor_touch', 'top', width - 1, height)
                  end
                  error('no ' .. needle, 0)
                end
                touch('History')
                shows(mirror, 'No recent')
                send('char', 'q')
              end)
              peripheral.wrap = wrap
              os.setComputerLabel('monitor')

              shell.run('webd', 'init')
              shell.run('service', 'enable', 'webd')
              waitUntil('webd', function() return listening(80) end)
              local file = fs.open('/rebooted', 'w')
              file.write('1')
              file.close()
              os.reboot()
            end)
            if not ok then os.setComputerLabel('E ' .. tostring(err)) end
            """;

    /** The server's own counters say how many others are about: they are for operators. */
    @GameTest(template = EMPTY_STRUCTURE)
    public void statusTellsAPlayerNothingAboutOthers(GameTestHelper helper) {
        var player = Players.join(helper, "status-player", new BlockPos(1, 2, 1));
        helper.assertTrue(player.type("trunkline status"), "anybody may ask");
        helper.assertTrue(keys(player).equals(java.util.List.of("commands.trunkline.status.racks")),
                "a player was told " + keys(player));
        player.messages.clear();
        helper.getLevel().getServer().getCommands().performPrefixedCommand(
                player.createCommandSourceStack().withPermission(2), "trunkline status");
        helper.assertTrue(keys(player).contains("commands.trunkline.status.computers"),
                "an operator was told " + keys(player));
        player.leave();
        helper.succeed();
    }

    private static java.util.List<String> keys(Players.Recorder player) {
        return player.messages.stream().map(message -> message.getContents()
                instanceof net.minecraft.network.chat.contents.TranslatableContents text ? text.getKey() : "").toList();
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 4 * LuaPacing.TIMEOUT_TICKS)
    public void routerAdministrationMonitorAndRebootRecovery(GameTestHelper helper) {
        var computer = new BlockPos(2, 2, 2);
        var monitor = computer.above();
        var router = new BlockPos(3, 2, 2);
        var cable = new BlockPos(3, 2, 1);
        var nic = new BlockPos(2, 2, 1);
        helper.setBlock(router, ModContent.ROUTER);
        helper.setBlock(cable, ModContent.COPPER_CABLE);
        helper.setBlock(nic, ModContent.NETWORK_INTERFACE);
        helper.setBlock(monitor, BuiltInRegistries.BLOCK.get(ResourceLocation.parse("computercraft:monitor_advanced")));
        Network.engine(helper).setDevicePassword(Network.pos(helper, router), "sekrit".getBytes(StandardCharsets.UTF_8));
        TestComputers.boot(helper, computer, "computer_advanced", PROGRAM);

        helper.startSequence()
                .thenWaitUntil(LuaPacing.paced(() -> {
                    var label = TestComputers.label(helper, computer);
                    if (label.startsWith("E ")) helper.fail(label);
                    helper.assertTrue(label.equals("recovered"), "computer says '" + label + "'");
                }))
                .thenExecute(() -> {
                    var rules = Network.engine(helper).router(Network.pos(helper, router)).firewall();
                    helper.assertTrue(rules.size() == 1 && !rules.get(0).allow() && rules.get(0).portLow() == 23,
                            "rules " + rules);
                    LOG.info("admin: router rules {}", rules);
                    Network.clear(helper, monitor, computer, nic, cable, router);
                })
                .thenSucceed();
    }
}
