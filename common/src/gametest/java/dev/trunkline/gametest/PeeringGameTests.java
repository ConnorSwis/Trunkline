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
import net.minecraft.world.level.block.Blocks;

/**
 * examples/provider/peer.lua between the border routers of three owners in a row: each announces its block, the middle
 * one carries the two ends to each other, and what was learned goes when a link breaks and comes back with it.
 */
public final class PeeringGameTests {
    private static final String[] NAMES = {"peer-a", "peer-b", "peer-c"};
    /** The cable which is broken and mended: between the second and the third router. */
    private static final BlockPos CUT = new BlockPos(5, 2, 2);

    private static final String PROGRAM = """
            local function save(name, text)
              local file = fs.open(name, 'w') file.write(text) file.close()
            end
            local function load(name)
              local file = fs.open(name, 'r')
              if not file then return nil end
              local text = file.readAll() file.close()
              return text ~= '' and textutils.unserialise(text) or nil
            end
            local function await(what, check, seconds)
              local deadline = os.clock() + (seconds or 90)
              while true do
                local value = check()
                if value then return value end
                if os.clock() > deadline then error('gave up: ' .. what, 0) end
                sleep(1)
              end
            end
            local ok, problem = pcall(function()
              local net = require('trunkline.net')
              local providers = require('trunkline.provider')
              local router = peripheral.find('trunkline_router')
              local self = SELF
              await('an address', function() return net.localAddress() end)
              local me = await('the registry', function() return providers.register(self.name) end)
              me = await('a block', function() return providers.requestPrefix(self.name, 27) end)
              local a, b, c, d = me.prefixes[1]:match('(%d+)%.(%d+)%.(%d+)%.(%d+)')
              -- On the router's screen, as the README says: an address of the block on the side of the computers,
              -- and one on each link.
              assert(router.setPort('south', { address = ('%s.%s.%s.%d/27'):format(a, b, c, d + 1) }))
              for side, address in pairs(self.links) do assert(router.setPort(side, { address = address })) end
              local public = await('an address of the block', function()
                trunkline.renew('eth0')
                sleep(1)
                local now = net.localAddress()
                return now and now:match('^20%.') and now
              end)
              save('/mine', textutils.serialise({ asn = me.asn, address = public }))
              local others = await('the neighbours', function() return load('/others') end)
              local peers = {}
              for i, link in ipairs(self.peers) do
                local them = others[link.name]
                peers[i] = { asn = them.asn, address = them.address, port = link.port, nextHop = link.nextHop,
                  secret = 'the same on both sides', preference = 100 }
              end
              local transit = {}
              if self.carries then
                transit[1] = { from = others[self.carries[1]].asn, to = others[self.carries[2]].asn, bothWays = true }
              end
              fs.copy('/rom/trunkline-test/provider', '/pkg/provider')
              assert(require('trunkline.store').writeTable('/etc/peer.cfg',
                { provider = self.name, peers = peers, transit = transit }))
              parallel.waitForAny(
                function()
                  shell.run('/pkg/provider/peer.lua')
                  error('peer.lua stopped', 0)
                end,
                function()
                  if not self.far then while true do sleep(60) end end
                  local far = others[self.far]
                  local function reaches() return (net.ping(far.address, nil, 3)) ~= nil end
                  await('the far end', reaches)
                  local routes = assert(router.routes())
                  save('/routes', textutils.serialise(routes, { allow_repetitions = true }))
                  os.setComputerLabel('reached')
                  await('the loss', function() return not reaches() end)
                  os.setComputerLabel('lost')
                  await('the far end again', reaches, 150)
                  os.setComputerLabel('again')
                  while true do sleep(60) end
                end)
            end)
            if not ok then
              save('/why', tostring(problem))
              os.setComputerLabel('E')
            end
            """;

    private static String config(int i) {
        return switch (i) {
            case 0 -> "{ name = 'peer-a', links = { east = '10.250.0.1/30' }, far = 'peer-c',"
                    + " peers = { { name = 'peer-b', port = 'east', nextHop = '10.250.0.2' } } }";
            case 1 -> "{ name = 'peer-b', links = { west = '10.250.0.2/30', east = '10.250.0.5/30' },"
                    + " carries = { 'peer-a', 'peer-c' }, peers = {"
                    + " { name = 'peer-a', port = 'west', nextHop = '10.250.0.1' },"
                    + " { name = 'peer-c', port = 'east', nextHop = '10.250.0.6' } } }";
            default -> "{ name = 'peer-c', links = { west = '10.250.0.6/30' },"
                    + " peers = { { name = 'peer-b', port = 'west', nextHop = '10.250.0.5' } } }";
        };
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 20 * LuaPacing.TIMEOUT_TICKS, batch = "peering_example")
    public void threeProvidersOfThreeOwnersPeer(GameTestHelper helper) {
        var engine = Network.engine(helper);
        var owners = new Players.Recorder[3];
        var computers = new int[3];
        for (int i = 0; i < 3; i++) {
            var router = new BlockPos(1 + 3 * i, 2, 2);
            owners[i] = Players.join(helper, NAMES[i] + "-owner", new BlockPos(1 + i, 2, 6));
            owners[i].setGameMode(GameType.SURVIVAL);
            Devices.place(helper, router, ModContent.ROUTER, owners[i]);
            Network.service(helper).changeSettings(Network.pos(helper, router), Map.of("role", "border"));
            helper.setBlock(router.south(), ModContent.COPPER_CABLE);
            helper.setBlock(router.south(2), ModContent.REGISTRY_NODE);
            Devices.place(helper, router.above().south(), ModContent.NETWORK_INTERFACE, owners[i]);
        }
        for (int x : new int[] {2, 3, 5, 6}) helper.setBlock(new BlockPos(x, 2, 2), ModContent.COPPER_CABLE);
        for (int i = 0; i < 3; i++) {
            var router = new BlockPos(1 + 3 * i, 2, 2);
            var id = TestComputers.boot(helper, router.above(), "computer_normal",
                    PROGRAM.replace("SELF", config(i)));
            computers[i] = id;
            engine.locked(() -> {
                engine.rights().set(engine.deviceId(Network.pos(helper, router)), id,
                        Set.of(ComputerRights.SETTINGS, ComputerRights.ROUTES));
                return null;
            });
        }
        Runnable failed = () -> {
            for (int i = 0; i < 3; i++) {
                var why = TestComputers.read(helper, computers[i], "why");
                if (!why.isEmpty()) throw new AssertionError(NAMES[i] + ": " + why + log(helper, computers));
            }
        };
        var first = new BlockPos(1, 3, 2);
        helper.startSequence()
                .thenWaitUntil(LuaPacing.paced(() -> {
                    failed.run();
                    for (int i = 0; i < 3; i++) {
                        helper.assertTrue(!TestComputers.read(helper, computers[i], "mine").isEmpty(),
                                NAMES[i] + " has no address yet");
                    }
                }))
                .thenExecute(() -> {
                    var all = new StringBuilder("{");
                    for (int i = 0; i < 3; i++) {
                        all.append("['").append(NAMES[i]).append("'] = ")
                                .append(TestComputers.read(helper, computers[i], "mine")).append(", ");
                    }
                    for (int i = 0; i < 3; i++) TestComputers.put(helper, computers[i], "others", all + "}");
                })
                .thenWaitUntil(LuaPacing.paced(() -> {
                    failed.run();
                    helper.assertTrue(TestComputers.label(helper, first).equals("reached"),
                            "not reached" + log(helper, computers));
                }))
                .thenExecute(() -> helper.setBlock(CUT, Blocks.AIR))
                .thenWaitUntil(LuaPacing.paced(() -> {
                    failed.run();
                    helper.assertTrue(TestComputers.label(helper, first).equals("lost"), "still there");
                }))
                .thenExecute(() -> helper.setBlock(CUT, ModContent.COPPER_CABLE))
                .thenWaitUntil(LuaPacing.paced(() -> {
                    failed.run();
                    helper.assertTrue(TestComputers.label(helper, first).equals("again"),
                            "not back" + log(helper, computers));
                }))
                .thenExecute(() -> {
                    for (var owner : owners) owner.leave();
                    for (int i = 0; i < 3; i++) {
                        var router = new BlockPos(1 + 3 * i, 2, 2);
                        Network.clear(helper, router.above(), router.above().south(), router.south(2), router.south(),
                                router);
                    }
                    for (int x : new int[] {2, 3, 5, 6}) Network.clear(helper, new BlockPos(x, 2, 2));
                })
                .thenSucceed();
    }

    private static String log(GameTestHelper helper, int[] computers) {
        var out = new StringBuilder();
        for (int i = 0; i < computers.length; i++) {
            out.append("\n").append(NAMES[i]).append(":\n")
                    .append(TestComputers.read(helper, computers[i], "srv/provider/peer/peer.log"));
        }
        return out.toString();
    }
}
