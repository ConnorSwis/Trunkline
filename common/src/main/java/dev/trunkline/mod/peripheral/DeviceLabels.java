package dev.trunkline.mod.peripheral;

import dev.trunkline.core.addr.DeviceId;
import dev.trunkline.core.engine.BlockList;
import dev.trunkline.core.engine.NetEngine;
import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.graph.NodePos;
import dev.trunkline.core.router.RouterState;
import dev.trunkline.mod.block.DeviceSettings;
import dev.trunkline.mod.net.NetworkService;
import java.util.Collections;
import java.util.Map;

/**
 * The names a switch, access point or tower keeps for devices ({@code setDevice}). They are this device's own view:
 * what a router's record says stays as it is.
 */
final class DeviceLabels {
    static final int MAX = 64;

    private DeviceLabels() {
    }

    static Map<DeviceId, String> read(NetEngine engine, NodePos pos) {
        var node = engine.node(pos);
        return BlockList.parse(node == null ? "" : node.attribute(DeviceSettings.LABELS));
    }

    /** Refused if another name could not be kept, or it cannot be shown; answers it as it will be kept. */
    static String check(NetEngine engine, NodePos pos, DeviceId id, String name) {
        var clean = RouterState.checkName(name);
        var kept = read(engine, pos);
        if (!clean.isEmpty() && !kept.containsKey(id) && kept.size() >= MAX) {
            throw new NetException("limit", "at most " + MAX + " named devices");
        }
        return clean;
    }

    /** After {@link #check}; an empty name forgets it. Server thread. */
    static void write(NetworkService service, NodePos pos, DeviceId id, String name) {
        var kept = read(service.engine(), pos);
        if (name.isEmpty()) kept.remove(id);
        else kept.put(id, name);
        service.changeSettings(pos, Collections.singletonMap(DeviceSettings.LABELS,
                kept.isEmpty() ? null : BlockList.format(kept)));
    }
}
