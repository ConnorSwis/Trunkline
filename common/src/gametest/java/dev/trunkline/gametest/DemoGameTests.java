package dev.trunkline.gametest;

import static dev.trunkline.gametest.GameTests.EMPTY_STRUCTURE;

import dev.trunkline.mod.ModContent;
import dev.trunkline.demo.DemoManager;
import dev.trunkline.mod.net.Positions;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.level.block.Blocks;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The demonstration built by its operator command in a real world, with its own computers setting themselves
 * up, then every service asked from an extra computer which knows nothing but the names.
 */
public final class DemoGameTests {
    private static final Logger LOG = LoggerFactory.getLogger("trunkline-test");
    /** Far from the test structures, high up. */
    private static final BlockPos ORIGIN = new BlockPos(5000, 120, 5000);

    private static final String PROBE = """
            local net = require('trunkline.net')
            local dns = require('trunkline.dns')
            local http = require('trunkline.http')
            local registry = require('trunkline.registry')

            local function report(line)
              local file = fs.open('/probe.log', 'a')
              file.writeLine(line)
              file.close()
              os.setComputerLabel(line)
            end
            local function check(value, code, message)
              if not value then error(tostring(message or code), 2) end
              return value
            end

            local ok, problem = pcall(function()
              repeat sleep(0.5) until trunkline.interfaces().eth0 and trunkline.interfaces().eth0.address

              for _, domain in ipairs({ NORTH, SOUTH }) do
                check(dns.resolveHost(domain))
              end
              report('dns ok')

              local page = check(http.get('http://' .. NORTH .. '/'))
              assert(page.status == 200 and page.body:find('Welcome to ' .. NORTH, 1, true), 'north page')
              page = check(http.get('http://' .. SOUTH .. '/'))
              assert(page.status == 200 and page.body:find('Sign the guestbook', 1, true), 'south page')
              report('web ok')

              page = check(http.post('http://' .. SOUTH .. '/guestbook', 'name=probe&message=hello-form',
                { ['Content-Type'] = 'application/x-www-form-urlencoded' }))
              assert(page.body:find('probe: hello-form', 1, true), 'guestbook: ' .. page.body)
              report('form ok')

              -- A computer without the key cannot change somebody's domain.
              local seed, public = trunkline.crypto.ed25519KeyPair()
              local file = fs.open('/' .. registry.keyPath(NORTH), 'w')
              file.write(textutils.serialise({ seed = trunkline.crypto.toHex(seed),
                public = trunkline.crypto.toHex(public) }))
              file.close()
              local reply, code = registry.setRecords(NORTH, { { n = NORTH, t = 'A', a = '10.9.9.9' } })
              assert(not reply and code == 'denied', 'forged change: ' .. tostring(code))
              report('all ok')
            end)
            if not ok then report('E ' .. tostring(problem)) end
            """;

    private static boolean command(GameTestHelper helper, String command) {
        var server = helper.getLevel().getServer();
        var result = new boolean[1];
        var source = server.createCommandSourceStack().withSuppressedOutput()
                .withCallback((success, value) -> result[0] = success && value > 0);
        server.getCommands().performPrefixedCommand(source, command);
        return result[0];
    }

    private static DemoManager demo(GameTestHelper helper) {
        return new DemoManager(Network.service(helper));
    }

    private static void force(GameTestHelper helper, boolean forced) {
        for (int x = (ORIGIN.getX() - 2) >> 4; x <= (ORIGIN.getX() + 16) >> 4; x++) {
            for (int z = (ORIGIN.getZ() - 2) >> 4; z <= (ORIGIN.getZ() + 14) >> 4; z++) {
                helper.getLevel().setChunkForced(x, z, forced);
            }
        }
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public static void theModHasItsScripts(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        helper.assertTrue(server.getResourceManager().getResource(net.minecraft.resources.ResourceLocation
                .fromNamespaceAndPath("computercraft", "lua/rom/modules/main/trunkline/pkg.lua")).isPresent(),
                "the mod has its scripts");
        helper.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 10 * LuaPacing.TIMEOUT_TICKS, batch = "demo")
    public void operatorBuildsTheDemonstrationAndEveryServiceAnswers(GameTestHelper helper) {
        var level = helper.getLevel();
        force(helper, true);
        var at = ORIGIN.getX() + " " + ORIGIN.getY() + " " + ORIGIN.getZ();
        // The test world is kept between runs: a run which failed may have left its demonstration standing.
        if (demo(helper).built()) helper.assertTrue(command(helper, "trunkline demo remove"), "old one not removed");
        for (var x = 13; x <= 14; x++) {
            for (var y = 0; y <= 1; y++) {
                level.setBlockAndUpdate(ORIGIN.offset(x, y, 11), Blocks.AIR.defaultBlockState());
                level.setBlockAndUpdate(ORIGIN.offset(x, y, 12), Blocks.AIR.defaultBlockState());
            }
        }

        // One block in the way: nothing at all is placed.
        var obstacle = ORIGIN.offset(4, 1, 1); // where web-north's computer goes
        level.setBlockAndUpdate(obstacle, Blocks.STONE.defaultBlockState());
        helper.assertTrue(!command(helper, "trunkline demo build " + at), "built over a block");
        helper.assertTrue(level.getBlockState(ORIGIN.offset(0, 0, 2)).isAir(), "placed something anyway");
        level.setBlockAndUpdate(obstacle, Blocks.AIR.defaultBlockState());

        helper.assertTrue(command(helper, "trunkline demo build " + at), "not built");
        helper.assertTrue(!command(helper, "trunkline demo build " + at), "built twice");
        var demo = demo(helper);
        var north = demo.northDomain();
        var south = demo.southDomain();
        var computers = demo.computers();
        var probe = ORIGIN.offset(14, 1, 11);
        var extra = List.of(ORIGIN.offset(13, 0, 12), ORIGIN.offset(14, 0, 12), ORIGIN.offset(14, 0, 11), probe);
        var positions = new BlockPos[] { demo.position("router-north"), demo.position("router-south") };
        var probeId = new int[1];

        helper.startSequence()
                .thenWaitUntil(LuaPacing.paced(() -> {
                    var failing = demo(helper).status().stream().filter(line -> !line.ok()).toList();
                    helper.assertTrue(failing.isEmpty(), "not ready: " + failing);
                }))
                .thenExecute(() -> {
                    demo(helper).status().forEach(line -> LOG.info("demo: {} {}", line.name(), line.detail()));
                    // Every chunk with a server computer keeps itself loaded by a working rack.
                    var racks = Network.service(helper).racks();
                    for (var server : List.of("dns-north", "web-north", "dns-south", "web-south")) {
                        var computer = demo(helper).position(server);
                        var chunk = new net.minecraft.world.level.ChunkPos(computer);
                        helper.assertTrue(racks.list().stream().anyMatch(rack -> rack.active()
                                && rack.pos().x() >> 4 == chunk.x && rack.pos().z() >> 4 == chunk.z),
                                "no working server rack for " + server);
                    }
                    helper.assertTrue(command(helper, "trunkline demo status"), "status command");
                    // scripts/release.py and scripts/server-test wait for exactly this many lines.
                    var listed = demo(helper).status().size();
                    helper.assertTrue(listed == 14, "demonstration status has " + listed + " lines, not 14");
                    level.setBlockAndUpdate(extra.get(0), ModContent.COPPER_CABLE.defaultBlockState());
                    level.setBlockAndUpdate(extra.get(1), ModContent.COPPER_CABLE.defaultBlockState());
                    level.setBlockAndUpdate(extra.get(2), ModContent.NETWORK_INTERFACE.defaultBlockState());
                    var constants = "local NORTH, SOUTH = '" + north + "', '" + south + "'\n";
                    probeId[0] = TestComputers.boot(helper, probe.subtract(helper.absolutePos(BlockPos.ZERO)),
                            "computer_advanced", constants + PROBE);
                })
                .thenWaitUntil(LuaPacing.paced(() -> {
                    var label = TestComputers.label(helper, probe.subtract(helper.absolutePos(BlockPos.ZERO)));
                    helper.assertTrue(label.equals("all ok") || label.startsWith("E "), "probe is at '" + label + "'");
                }))
                .thenExecute(() -> {
                    var verdict = TestComputers.label(helper, probe.subtract(helper.absolutePos(BlockPos.ZERO)));
                    helper.assertTrue(verdict.equals("all ok"), verdict);
                    LOG.info("demo: probe\n{}", TestComputers.read(helper, probeId[0], "probe.log"));
                    for (var pos : extra.reversed()) level.setBlockAndUpdate(pos, Blocks.AIR.defaultBlockState());
                    helper.assertTrue(command(helper, "trunkline demo remove"), "not removed");
                    var engine = Network.engine(helper);
                    for (var pos : positions) {
                        helper.assertTrue(level.getBlockState(pos).isAir(), "block left at " + pos);
                        helper.assertTrue(engine.node(Positions.node(level, pos)) == null, "node left at " + pos);
                    }
                    for (var x = -1; x <= 14; x++) {
                        for (var y = 0; y <= 2; y++) {
                            for (var z = 1; z <= 12; z++) {
                                helper.assertTrue(level.getBlockState(ORIGIN.offset(x, y, z)).isAir(),
                                        "left over at " + x + " " + y + " " + z);
                            }
                        }
                    }
                    var registry = engine.registry();
                    helper.assertTrue(engine.locked(() -> registry.owner(north) == null && registry.owner(south) == null),
                            "domains left registered");
                    helper.assertTrue(!demo(helper).built(), "still recorded as built");
                    computers.values().forEach(id -> helper.assertTrue(
                            engine.host(id).provision() == null, "provision left on " + id));
                    force(helper, false);
                })
                .thenSucceed();
    }
}
