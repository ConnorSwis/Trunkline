package dev.trunkline.gametest;

import static dev.trunkline.gametest.GameTests.EMPTY_STRUCTURE;

import dev.trunkline.mod.ModContent;
import dev.trunkline.mod.rack.RackManager;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;

/** Racks share their quotas, so everything about them is one test, in chunks nothing else loads. */
public final class RackGameTests {
    /** A position in the middle of a chunk a long way from the test structures. */
    private static BlockPos remote(GameTestHelper helper, int chunk) {
        var origin = helper.absolutePos(BlockPos.ZERO);
        var target = new ChunkPos((origin.getX() >> 4) + 256 + chunk * 8, origin.getZ() >> 4);
        // Not helper.relativePos, which mirrors positions around the structure in this version.
        var position = new BlockPos(target.getMinBlockX() + 7, origin.getY() + 1, target.getMinBlockZ() + 7)
                .subtract(origin);
        helper.assertTrue(new ChunkPos(helper.absolutePos(position)).equals(target), "wrong chunk");
        return position;
    }

    private static boolean ticking(GameTestHelper helper, BlockPos pos) {
        return helper.getLevel().shouldTickBlocksAt(new ChunkPos(helper.absolutePos(pos)).toLong());
    }

    private static RackManager.Rack rack(GameTestHelper helper, BlockPos pos) {
        var rack = Network.service(helper).racks().get(Network.pos(helper, pos));
        helper.assertTrue(rack != null, "no rack recorded at " + pos);
        return rack;
    }

    private static final String WATCH = """
            local beats = 0
            while true do
              local rack = peripheral.find('trunkline_rack')
              local status = rack and rack.info()
              beats = beats + 1
              os.setComputerLabel(table.concat({beats, tostring(status and status.active),
                tostring(trunkline.interfaces().eth0 ~= nil)}, ' '))
              sleep(0.5)
            end
            """;

    // Racks share quotas and one test removes all of them: each such test runs in a batch of its own.
    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = LuaPacing.TIMEOUT_TICKS, batch = "racks")
    public void racksKeepTheirChunkRunningWithinQuotas(GameTestHelper helper) {
        var service = Network.service(helper);
        var racks = service.racks();
        racks.list().forEach(stale -> racks.remove(stale.pos())); // left by an interrupted run
        var config = service.config().racks;
        var first = remote(helper, 0);
        var sameChunk = first.offset(2, 0, 0);
        var computer = first.offset(0, 0, 1);
        var nic = computer.offset(1, 0, 0);
        var second = remote(helper, 1);
        var third = remote(helper, 2);

        int allowed = config.maxInterfaces;
        config.maxInterfaces = 0;
        helper.setBlock(first, ModContent.SERVER_RACK);
        helper.setBlock(sameChunk, ModContent.SERVER_RACK);
        helper.setBlock(second, ModContent.SERVER_RACK);
        helper.setBlock(third, ModContent.SERVER_RACK);
        // The per-player quota is about racks somebody owns.
        var owner = java.util.UUID.randomUUID();
        for (var position : new BlockPos[] { first, sameChunk, second, third }) {
            racks.add(Network.pos(helper, position), owner);
        }
        helper.assertTrue(rack(helper, first).active(), rack(helper, first).status());
        helper.assertTrue(!rack(helper, sameChunk).active()
                && rack(helper, sameChunk).status().contains("chunk"), rack(helper, sameChunk).status());
        helper.assertTrue(rack(helper, second).active(), rack(helper, second).status());
        helper.assertTrue(!rack(helper, third).active()
                && rack(helper, third).status().contains("owner"), rack(helper, third).status());

        // Racks nobody owns count only towards the server's quota: more than a player may have all work.
        var unowned = new BlockPos[] { remote(helper, 3), remote(helper, 4), remote(helper, 5) };
        for (var position : unowned) helper.setBlock(position, ModContent.SERVER_RACK);
        helper.assertTrue(unowned.length > config.maxPerPlayer, "this needs more racks than a player may have");
        for (var position : unowned) helper.assertTrue(rack(helper, position).active(), rack(helper, position).status());
        Network.clear(helper, unowned);

        var restored = new RackManager(helper.getLevel().getServer(), config);
        restored.load(racks.save());
        helper.assertTrue(restored.list().stream().map(RackManager.Rack::device).toList()
                .equals(racks.list().stream().map(RackManager.Rack::device).toList()), "racks changed by saving");

        helper.setBlock(nic, ModContent.NETWORK_INTERFACE);
        TestComputers.boot(helper, computer, WATCH);

        var beats = new int[1];
        helper.startSequence()
                // The rack serves no interfaces yet, though the computer and the block are side by side.
                .thenIdle(200)
                .thenWaitUntil(LuaPacing.paced(() -> {
                    helper.assertTrue(ticking(helper, first), "the rack chunk stopped");
                    var parts = TestComputers.label(helper, computer).split(" ");
                    helper.assertTrue(parts.length == 3 && parts[1].equals("true") && parts[2].equals("false"),
                            "computer says " + String.join(" ", parts));
                    beats[0] = Integer.parseInt(parts[0]);
                }))
                .thenExecute(() -> config.maxInterfaces = allowed)
                // Longer than the ticket lasts and than CC keeps a computer whose block stopped ticking.
                .thenIdle(200)
                .thenWaitUntil(LuaPacing.paced(() -> {
                    var parts = TestComputers.label(helper, computer).split(" ");
                    helper.assertTrue(parts[2].equals("true"), "no interface yet");
                    helper.assertTrue(Integer.parseInt(parts[0]) > beats[0], "the computer is not running");
                    helper.assertTrue(rack(helper, first).loadedTicks() > 300, "loaded ticks");
                }))
                .thenExecute(() -> {
                    Network.clear(helper, computer, nic, sameChunk, second, third);
                    helper.setBlock(first, Blocks.AIR);
                    helper.assertTrue(racks.list().isEmpty(), "records left behind: " + racks.list());
                })
                .thenIdle(5)
                .thenWaitUntil(LuaPacing.paced(() -> {
                    helper.assertTrue(!ticking(helper, first), "chunk still ticking without a rack");
                    helper.assertTrue(!ticking(helper, second), "second chunk still ticking");
                }))
                .thenSucceed();
    }
}
