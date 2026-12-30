package dev.trunkline.gametest;

import static dev.trunkline.gametest.GameTests.EMPTY_STRUCTURE;

import dev.trunkline.core.addr.Cidr;
import dev.trunkline.core.addr.Ip4;
import dev.trunkline.core.host.HostStack;
import dev.trunkline.mod.ModContent;
import dev.trunkline.mod.block.Lights;
import dev.trunkline.mod.net.StatusLights;
import dev.trunkline.mod.block.DeviceStates;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import org.slf4j.LoggerFactory;

/** The lights of the devices follow what is really connected and really moving. */
public final class LightGameTests {
    private static final int WAIT = 45;

    private static Lights lights(GameTestHelper helper, BlockPos pos) {
        return helper.getBlockState(pos).getValue(Lights.PROPERTY);
    }

    private static void expect(GameTestHelper helper, BlockPos pos, Lights expected, String when) {
        var found = lights(helper, pos);
        helper.assertTrue(found == expected, when + ": " + helper.getBlockState(pos).getBlock().getDescriptionId()
                + " at " + pos + " shows " + found + ", not " + expected);
    }

    private static HostStack host(GameTestHelper helper, int id, BlockPos nic, String address) {
        var engine = Network.engine(helper);
        engine.attachNic(id, "eth0", Network.pos(helper, nic));
        var host = engine.host(id);
        host.configureStatic("eth0", new Cidr(Ip4.parse(address), 24), null, List.of());
        host.start();
        return host;
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 600)
    public void lightsFollowPluggingTrafficAndUnplugging(GameTestHelper helper) {
        var left = new BlockPos(0, 2, 1);
        var wire = left.east();
        var hub = wire.east();
        var far = hub.east();
        var right = far.east();
        var a = new HostStack[1];
        var pinging = new boolean[1];
        helper.setBlock(left, ModContent.NETWORK_INTERFACE);
        a[0] = host(helper, 7001, left, "10.77.0.1");
        helper.onEachTick(() -> {
            if (pinging[0] && helper.getTick() % 5 == 0) a[0].ping(Ip4.parse("10.77.0.2"), 8);
        });
        helper.startSequence()
                .thenExecuteAfter(WAIT, () -> {
                    expect(helper, left, Lights.OFF, "nothing plugged in");
                    helper.setBlock(wire, ModContent.COPPER_CABLE);
                })
                .thenExecuteAfter(WAIT, () -> {
                    expect(helper, left, Lights.OFF, "a cable which leads nowhere");
                    helper.setBlock(hub, ModContent.NETWORK_SWITCH);
                    helper.setBlock(far, ModContent.COPPER_CABLE);
                    helper.setBlock(right, ModContent.NETWORK_INTERFACE);
                })
                .thenExecuteAfter(WAIT, () -> {
                    expect(helper, left, Lights.IDLE, "plugged in");
                    expect(helper, hub, Lights.IDLE, "plugged in");
                    expect(helper, right, Lights.OFF, "an interface without a computer");
                    host(helper, 7002, right, "10.77.0.2");
                })
                .thenExecuteAfter(WAIT, () -> {
                    expect(helper, right, Lights.IDLE, "computer attached");
                    pinging[0] = true;
                })
                .thenExecuteAfter(WAIT, () -> {
                    expect(helper, left, Lights.BUSY, "traffic");
                    expect(helper, hub, Lights.BUSY, "traffic");
                    expect(helper, right, Lights.BUSY, "traffic");
                    pinging[0] = false;
                })
                // Busy is held for some looks after the last traffic.
                .thenExecuteAfter(WAIT + 20 * (StatusLights.BUSY_LOOKS + 1), () -> {
                    expect(helper, left, Lights.IDLE, "traffic over");
                    expect(helper, hub, Lights.IDLE, "traffic over");
                    helper.setBlock(wire, net.minecraft.world.level.block.Blocks.AIR);
                })
                .thenExecuteAfter(WAIT, () -> {
                    expect(helper, left, Lights.OFF, "unplugged");
                    expect(helper, hub, Lights.IDLE, "still linked on the other side");
                    Network.clear(helper, left, hub, far, right);
                })
                .thenSucceed();
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 300)
    public void theTopMastFollowsItsTower(GameTestHelper helper) {
        var hub = new BlockPos(1, 2, 1);
        var tower = hub.east();
        var lower = tower.above();
        var top = lower.above();
        var point = hub.west();
        var router = hub.north();
        helper.setBlock(router, ModContent.ROUTER);
        helper.setBlock(tower, ModContent.RADIO_TOWER);
        helper.setBlock(lower, ModContent.TOWER_MAST);
        helper.setBlock(top, ModContent.TOWER_MAST);
        helper.setBlock(hub, ModContent.NETWORK_SWITCH);
        helper.setBlock(point, ModContent.ACCESS_POINT);
        // Keyed, so that no other test's cellphone or wireless computer joins: a client would keep them lit.
        Network.service(helper).changeSettings(Network.pos(helper, tower),
                java.util.Map.of("channel", "lights-mast", "key", "lights-key"));
        Network.service(helper).changeSettings(Network.pos(helper, point),
                java.util.Map.of("ssid", "lights-ap", "key", "lights-key", "range", "8"));
        helper.startSequence()
                .thenExecuteAfter(WAIT + 20, () -> {
                    expect(helper, tower, Lights.IDLE, "wired");
                    expect(helper, top, Lights.IDLE, "top mast");
                    expect(helper, lower, Lights.OFF, "mast under another");
                    expect(helper, point, Lights.IDLE, "wired");
                    helper.setBlock(hub, net.minecraft.world.level.block.Blocks.AIR);
                })
                .thenExecuteAfter(WAIT + 20, () -> {
                    expect(helper, tower, Lights.OFF, "uplink removed");
                    expect(helper, top, Lights.OFF, "uplink removed");
                    expect(helper, point, Lights.OFF, "uplink removed");
                    Network.clear(helper, top, lower, tower, point, router);
                })
                .thenSucceed();
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 200)
    public void aLightChangeSavesNothingAndLeavesTheRestAlone(GameTestHelper helper) {
        var phone = new BlockPos(1, 2, 1);
        var hub = phone.east();
        helper.setBlock(phone, ModContent.PHONE);
        helper.setBlock(hub, ModContent.NETWORK_SWITCH);
        var phones = Network.engine(helper).phones();
        phones.configure(phones.hostId(Network.pos(helper, phone)),
                new dev.trunkline.core.phone.PhoneConfig("101", null, null, null, null));
        helper.startSequence()
                .thenExecuteAfter(WAIT, () -> {
                    var level = helper.getLevel();
                    var service = Network.service(helper);
                    var engine = Network.engine(helper);
                    expect(helper, phone, Lights.IDLE, "linked");
                    expect(helper, hub, Lights.IDLE, "linked");
                    var at = helper.absolutePos(phone);
                    var entity = level.getBlockEntity(at);
                    var saved = entity.saveWithoutMetadata(level.registryAccess());
                    var node = Network.node(helper, phone);
                    // Stale states, as after a reload; then one look puts them right.
                    helper.setBlock(phone, helper.getBlockState(phone).setValue(Lights.PROPERTY, Lights.BUSY)
                            .setValue(DeviceStates.CALL, DeviceStates.Call.RINGING));
                    helper.setBlock(hub, helper.getBlockState(hub).setValue(Lights.PROPERTY, Lights.OFF));
                    long version = engine.graphVersion();
                    var chunk = level.getChunkAt(at);
                    var other = level.getChunkAt(helper.absolutePos(hub));
                    chunk.setUnsaved(false);
                    other.setUnsaved(false);
                    service.lights().checkAll();
                    helper.assertTrue(!chunk.isUnsaved() && !other.isUnsaved(), "a light change marked the chunk");
                    expect(helper, phone, Lights.IDLE, "looked again");
                    expect(helper, hub, Lights.IDLE, "looked again");
                    helper.assertTrue(helper.getBlockState(phone).getValue(DeviceStates.CALL) == DeviceStates.Call.IDLE,
                            "a stale call state stayed");
                    helper.assertTrue(engine.graphVersion() == version, "the graph changed");
                    helper.assertTrue(node.equals(Network.node(helper, phone)), "the node changed");
                    helper.assertTrue(level.getBlockEntity(at) == entity
                            && saved.equals(entity.saveWithoutMetadata(level.registryAccess())), "block entity changed");
                    Network.clear(helper, phone, hub);
                })
                .thenSucceed();
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 300)
    public void twoHundredDevicesCostLittle(GameTestHelper helper) {
        var placed = new ArrayList<BlockPos>();
        for (int i = 0; i < 200; i++) {
            var pos = new BlockPos(i % 8, 1 + i / 64, i / 8 % 8);
            helper.setBlock(pos, i % 4 == 3 ? ModContent.NETWORK_INTERFACE : ModContent.NETWORK_SWITCH);
            placed.add(pos);
        }
        helper.startSequence()
                .thenExecuteAfter(WAIT, () -> {
                    var lights = Network.service(helper).lights();
                    expect(helper, placed.get(0), Lights.IDLE, "200 devices");
                    long start = System.nanoTime();
                    lights.checkAll();
                    long first = System.nanoTime() - start;
                    start = System.nanoTime();
                    for (int i = 0; i < 20; i++) lights.checkAll();
                    long each = (System.nanoTime() - start) / 20;
                    LoggerFactory.getLogger("trunkline-lights").info(
                            "Lights of 200 devices: {} us a full round with a new topology, so {} us a tick",
                            each / 1000, each / 20_000);
                    LoggerFactory.getLogger("trunkline-lights").info("First round: {} us", first / 1000);
                    // A full round is spread over 20 ticks; each of those above also rebuilt the topology.
                    helper.assertTrue(each < 100_000_000L, "a round took " + each / 1_000_000 + " ms");
                    Network.clear(helper, placed.toArray(BlockPos[]::new));
                })
                .thenSucceed();
    }
}
