package dev.trunkline.testing;

import dev.trunkline.core.engine.NetEngine;
import dev.trunkline.core.engine.NetLimits;
import dev.trunkline.core.graph.Medium;
import dev.trunkline.core.graph.NodeKind;
import dev.trunkline.core.graph.NodePos;
import dev.trunkline.core.graph.NodeSpec;
import dev.trunkline.luabridge.TrunklineLuaApi;
import java.util.HashMap;
import java.util.Map;

/**
 * A {@link LuaWorld} whose computers share one real {@link NetEngine}: blocks are placed in its graph, each
 * computer gets the real {@code trunkline} global, and engine events are queued on the real computers.
 */
final class NetworkWorld implements AutoCloseable {
    final LuaWorld lua;
    final NetEngine engine;
    private final Map<Integer, LuaNode> nodes = new HashMap<>();

    NetworkWorld() {
        this(new NetLimits());
    }

    /** @param rom further ROM layers, as {@link LuaWorld} takes them. */
    NetworkWorld(NetLimits limits, java.nio.file.Path... rom) {
        lua = new LuaWorld(rom);
        engine = new NetEngine(limits, 1234, (hostId, name, args) -> {
            var node = nodes.get(hostId);
            if (node != null) node.computer().queueEvent(name, args);
        });
        lua.onTick(engine::tick);
    }

    static NodePos at(int x, int y, int z) {
        return new NodePos("minecraft:overworld", x, y, z);
    }

    void device(NodePos pos, NodeKind kind) {
        engine.put(NodeSpec.device(pos, kind));
    }

    void cable(NodePos pos) {
        engine.put(NodeSpec.cable(pos, Medium.COPPER));
    }

    /** A computer with a wired interface "eth0" whose interface block is at {@code nic}. Not yet turned on. */
    LuaNode computer(int id, NodePos nic) {
        return attach(id, lua.computer(id), nic);
    }

    /** As {@link #computer(int, NodePos)}, with a screen of its own size; {@code colour} false is greyscale. */
    LuaNode computer(int id, NodePos nic, int width, int height, boolean colour) {
        return attach(id, lua.computer(id, width, height, colour), nic);
    }

    /** A computer whose one interface "wlan0" is a wireless card at {@code at}, not yet joined or turned on. */
    LuaNode wireless(int id, NodePos at) {
        var node = lua.computer(id);
        nodes.put(id, node);
        node.addApi(new TrunklineLuaApi(engine, id));
        engine.attachWireless(id, "wlan0", engine.newDeviceId(), at);
        return node;
    }

    private LuaNode attach(int id, LuaNode node, NodePos nic) {
        nodes.put(id, node);
        node.addApi(new TrunklineLuaApi(engine, id));
        device(nic, NodeKind.NIC);
        engine.attachNic(id, "eth0", nic);
        return node;
    }

    @Override
    public void close() {
        lua.close();
    }
}
