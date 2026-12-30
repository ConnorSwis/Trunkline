package dev.trunkline.mod.net;

import static dev.trunkline.gametest.GameTests.EMPTY_STRUCTURE;

import dev.trunkline.core.addr.Cidr;
import dev.trunkline.core.addr.DeviceId;
import dev.trunkline.core.addr.Ip4;
import dev.trunkline.core.engine.NetEngine;
import dev.trunkline.core.engine.NetLimits;
import dev.trunkline.core.firewall.Rule;
import dev.trunkline.core.graph.NodePos;
import dev.trunkline.core.graph.NodeSpec;
import dev.trunkline.core.persist.Tree;
import dev.trunkline.mod.ModContent;
import dev.trunkline.mod.TrunklineConfig;
import dev.trunkline.mod.persist.WorldStore;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.storage.LevelResource;

/** Lives in this package to open stored data the way the server does at start. */
public final class PersistenceGameTests {
    @GameTest(template = EMPTY_STRUCTURE)
    public void theGraphSurvivesSaveAndLoad(GameTestHelper helper) {
        var service = NetworkService.current();
        var engine = service.engine();
        var blocks = List.of(ModContent.COPPER_CABLE, ModContent.ROUTER, ModContent.FIBER_CABLE,
                ModContent.NETWORK_SWITCH, ModContent.NETWORK_INTERFACE, ModContent.REGISTRY_NODE);
        var positions = new ArrayList<NodePos>();
        var placed = new ArrayList<BlockPos>();
        for (int i = 0; i < blocks.size(); i++) {
            var pos = new BlockPos(i, 2, 1);
            helper.setBlock(pos, blocks.get(i));
            placed.add(pos);
            positions.add(Positions.node(helper.getLevel(), helper.absolutePos(pos)));
        }
        var router = positions.get(1);
        // A plain router: a home router, as newly placed, has no routes of its own to keep (docs/HANDBOOK.md).
        service.changeSettings(router, java.util.Map.of(dev.trunkline.mod.block.DeviceSettings.ROLE, "routed"));
        engine.router(router).addRoute(Cidr.parse("10.77.0.0/16"), Ip4.parse("10.1.2.3"), 7);
        engine.router(router).setFirewall(List.of(new Rule(false, "stream", null, null, 80, 81)));
        engine.setDevicePassword(router, "kept".getBytes(StandardCharsets.UTF_8));
        engine.tick(helper.getLevel().getServer().getTickCount()); // ports get their addresses

        List<NodeSpec> specs = positions.stream().map(engine::node).toList();
        List<DeviceId> ids = positions.stream().map(engine::deviceId).toList();
        var ports = engine.router(router).ports().stream().map(p -> p.config()).toList();
        helper.assertTrue(ports.stream().anyMatch(p -> p.address() != null), "no port was given an address");

        // Through the real save path to the file the server reads at start.
        var server = helper.getLevel().getServer();
        server.overworld().getDataStorage().save();
        WorldStore.get(server).flush();
        var file = server.getWorldPath(LevelResource.ROOT).resolve("data").resolve(NetworkData.NAME + ".dat");
        CompoundTag stored;
        try {
            stored = NbtIo.readCompressed(file, NbtAccounter.unlimitedHeap()).getCompound("data");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        var loaded = new NetworkService(server, new TrunklineConfig(), new NetworkData(roundTrip(stored))).engine();
        helper.assertTrue(loaded != null, "the stored network did not load");

        for (int i = 0; i < positions.size(); i++) {
            var pos = positions.get(i);
            helper.assertTrue(specs.get(i).equals(loaded.node(pos)), "node changed: " + loaded.node(pos));
            helper.assertTrue(java.util.Objects.equals(ids.get(i), loaded.deviceId(pos)), "device id changed at " + pos);
        }
        var after = loaded.router(router);
        helper.assertTrue(after.ports().stream().map(p -> p.config()).toList().equals(ports), "ports changed");
        helper.assertTrue(after.firewall().equals(engine.router(router).firewall()), "firewall changed");
        helper.assertTrue(after.routes().stream().anyMatch(r -> r.prefix().toString().equals("10.77.0.0/16")
                && r.metric() == 7), "static route lost");
        helper.assertTrue(loaded.unlockDevice(12345, router, "kept".getBytes(StandardCharsets.UTF_8)), "password lost");

        placed.forEach(pos -> helper.setBlock(pos, Blocks.AIR));
        helper.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void dataFromAnEarlierVersionIsKeptUntouched(GameTestHelper helper) {
        // As saved before 0.4.0-dev.1: a version and no marker.
        var tree = new Tree().put("version", 9).put("now", 5);
        var stored = new CompoundTag();
        stored.put(NetworkData.NETWORK, TreeNbt.write(tree));
        stored.put(NetworkData.RACKS, new CompoundTag());
        var data = new NetworkData(stored.copy());

        var service = new NetworkService(helper.getLevel().getServer(), new TrunklineConfig(), data);

        helper.assertTrue(service.engine() == null, "an earlier version was opened");
        helper.assertTrue(!data.isDirty(), "unusable data would be rewritten");
        helper.assertTrue(data.save(new CompoundTag(), helper.getLevel().registryAccess()).equals(stored),
                "the stored data would change");
        helper.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void dataFromANewerVersionIsKeptUntouched(GameTestHelper helper) {
        var tree = new NetEngine(new NetLimits(), 1, (id, name, args) -> {
        }).save().put("version", 99);
        var stored = new CompoundTag();
        stored.put(NetworkData.NETWORK, TreeNbt.write(tree));
        stored.put(NetworkData.RACKS, new CompoundTag());
        var data = new NetworkData(stored.copy());

        var service = new NetworkService(helper.getLevel().getServer(), new TrunklineConfig(), data);

        helper.assertTrue(service.engine() == null, "a newer version was opened");
        helper.assertTrue(!data.isDirty(), "unusable data would be rewritten");
        helper.assertTrue(data.save(new CompoundTag(), helper.getLevel().registryAccess()).equals(stored),
                "the stored data would change");
        helper.succeed();
    }

    private static CompoundTag roundTrip(CompoundTag tag) {
        try {
            var bytes = new ByteArrayOutputStream();
            NbtIo.write(tag, new DataOutputStream(bytes));
            return NbtIo.read(new DataInputStream(new ByteArrayInputStream(bytes.toByteArray())));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
