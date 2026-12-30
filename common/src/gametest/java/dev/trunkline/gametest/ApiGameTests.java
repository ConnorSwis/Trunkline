package dev.trunkline.gametest;

import static dev.trunkline.gametest.GameTests.EMPTY_STRUCTURE;

import dev.trunkline.api.Connection;
import dev.trunkline.api.Datagram;
import dev.trunkline.api.ServiceHost;
import dev.trunkline.api.SocketState;
import dev.trunkline.api.TrunklineApi;
import dev.trunkline.api.TrunklineException;
import dev.trunkline.api.TrunklineNetwork;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;

/** The public API used as another mod would: this test imports nothing of Trunkline but {@code dev.trunkline.api}. */
public final class ApiGameTests {
    private static final BlockPos LEFT = new BlockPos(1, 2, 1);
    private static final BlockPos CABLE = new BlockPos(2, 2, 1);
    private static final BlockPos HUB = new BlockPos(3, 2, 1);
    private static final BlockPos CABLE_2 = new BlockPos(4, 2, 1);
    private static final BlockPos RIGHT = new BlockPos(5, 2, 1);

    private static Block copper() {
        return BuiltInRegistries.BLOCK.get(ResourceLocation.fromNamespaceAndPath("trunkline", "copper_cable"));
    }

    private static TrunklineNetwork network(GameTestHelper helper) {
        return TrunklineApi.get(helper.getLevel().getServer());
    }

    private static ServiceHost host(GameTestHelper helper, BlockPos pos) {
        return network(helper).serviceHost(helper.getLevel(), helper.absolutePos(pos));
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 600)
    public void aBlockOfAnotherModServesDatagramsAndStreams(GameTestHelper helper) {
        helper.assertTrue(TrunklineApi.VERSION == 1, "API version");
        helper.setBlock(LEFT, ApiTestContent.SERVICE);
        helper.setBlock(CABLE, copper());
        helper.setBlock(HUB, ApiTestContent.HUB);
        helper.setBlock(CABLE_2, copper());
        helper.setBlock(RIGHT, ApiTestContent.SERVICE);

        var network = network(helper);
        var status = network.status(helper.getLevel(), helper.absolutePos(HUB)).orElseThrow();
        helper.assertTrue(status.kind().equals("switch") && status.linked() && status.deviceId() != null,
                "hub: " + status);
        helper.assertTrue(network.status(helper.getLevel(), helper.absolutePos(LEFT.above())).isEmpty(), "air");
        try {
            host(helper, HUB);
            helper.fail("a switch has no service host");
        } catch (TrunklineException e) {
            helper.assertTrue(e.code().equals("invalid"), e.code());
        }

        var left = host(helper, LEFT);
        var right = host(helper, RIGHT);
        left.configureStatic("10.7.0.1/24", null);
        right.configureStatic("10.7.0.2/24", null);
        List<String> events = new CopyOnWriteArrayList<>();
        right.onEvent((name, args) -> events.add(name));

        int inbox = right.openDatagram(700);
        int outbox = left.openDatagram(0);
        int listener = right.listen(800);
        var client = new int[1];
        var server = new ArrayList<Connection>();
        var datagram = new ArrayList<Datagram>();
        var text = new StringBuilder();

        helper.startSequence()
                .thenWaitUntil(() -> {
                    left.sendDatagram(outbox, "10.7.0.2", 700, "ping".getBytes(StandardCharsets.UTF_8));
                    right.receiveDatagram(inbox).ifPresent(datagram::add);
                    helper.assertTrue(!datagram.isEmpty(), "no datagram yet");
                })
                .thenExecute(() -> {
                    var first = datagram.getFirst();
                    helper.assertTrue(first.address().equals("10.7.0.1")
                            && new String(first.data(), StandardCharsets.UTF_8).equals("ping"), "datagram: " + first);
                    helper.assertTrue(events.contains("trunkline_datagram"), "events: " + events);
                    client[0] = left.connect("10.7.0.2", 800);
                })
                .thenWaitUntil(() -> {
                    right.accept(listener).ifPresent(server::add);
                    helper.assertTrue(!server.isEmpty() && left.state(client[0]) == SocketState.ESTABLISHED,
                            "not connected");
                })
                .thenExecute(() -> helper.assertTrue(
                        left.send(client[0], "hello".getBytes(StandardCharsets.UTF_8)) == 5, "send"))
                .thenWaitUntil(() -> {
                    right.receive(server.getFirst().socket(), 100)
                            .ifPresent(d -> text.append(new String(d, StandardCharsets.UTF_8)));
                    helper.assertTrue(text.toString().equals("hello"), "got '" + text + "'");
                })
                .thenExecute(() -> {
                    var path = left.diagnose("10.7.0.2", 800);
                    helper.assertTrue(!path.isEmpty() && path.stream().allMatch(d -> d.ok()), "path: " + path);
                    helper.assertTrue(network.diagnose(helper.getLevel(), helper.absolutePos(RIGHT)).stream()
                            .anyMatch(d -> d.check().equals("link") && d.ok()), "block diagnosis");
                    var traffic = network.status(helper.getLevel(), helper.absolutePos(HUB)).orElseThrow();
                    helper.assertTrue(traffic.rxPackets() > 0, "no traffic counted: " + traffic);
                    left.close(client[0]);
                    helper.setBlock(RIGHT, Blocks.AIR);
                    try {
                        right.address();
                        helper.fail("the host outlived its block");
                    } catch (TrunklineException e) {
                        helper.assertTrue(e.code().equals("not_found"), e.code());
                    }
                    for (var pos : new BlockPos[] { LEFT, CABLE, HUB, CABLE_2 }) helper.setBlock(pos, Blocks.AIR);
                })
                .thenSucceed();
    }
}
