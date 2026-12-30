package dev.trunkline.mod.locker;

import dev.trunkline.core.addr.DeviceId;
import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.graph.NodeKind;
import dev.trunkline.core.graph.NodePos;
import dev.trunkline.core.locker.LockerCommands;
import dev.trunkline.core.locker.LockerKey;
import dev.trunkline.core.locker.Lockers;
import dev.trunkline.core.host.WirelessNetwork;
import dev.trunkline.mod.TrunklineMod;
import dev.trunkline.mod.net.NetworkService;
import dev.trunkline.mod.net.Positions;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * Keeps every locker answering on the network, loaded or not: its built-in host, its Wi-Fi and its port. Server
 * thread only.
 */
public final class LockerMachines {
    private static final String WLAN = "wlan0";
    private static final SecureRandom RANDOM = new SecureRandom();

    private final NetworkService service;
    private final Set<NodePos> attached = new LinkedHashSet<>();
    private boolean restored;




    public LockerMachines(NetworkService service) {
        this.service = service;
    }

    private LockerData data() {
        return LockerData.get(service.server());
    }

    private int host(NodePos pos) {
        return service.engine().builtinHost(pos).id;
    }

    /** A locker was placed, loaded or restored after a restart. */
    public void blockPresent(NodePos pos) {
        var level = service.server().getLevel(Positions.dimension(pos));
        if (level != null && level.isLoaded(Positions.block(pos))
                && level.getBlockEntity(Positions.block(pos)) instanceof LockerBlockEntity locker) {
            locker.entry();
        }
        adoptPassword(pos);
        if (attached.contains(pos)) return;
        try {
            var engine = service.engine();
            int host = host(pos);
            engine.lockers().attach(host, handler(pos));
            var entry = data().entry(pos);
            if (entry.wifiDevice != 0) {
                engine.attachWireless(host, WLAN, new DeviceId(entry.wifiDevice), pos);
                engine.pickWireless(host, WLAN, entry.ssid, entry.wifiKey, entry.wifiKind, entry.wifiOwner);
            }
            attached.add(pos);
        } catch (NetException e) {
            TrunklineMod.LOG.warn("The locker at {} cannot use the network: {}", pos, e.getMessage());
        }
    }

    /**
     * Sets, or with null removes, the locker's password. The network keeps the same one for the block, so that a
     * computer's {@code unlock} takes it.
     */
    public void setPassword(LockerBlockEntity locker, byte[] password) {
        var pos = Positions.node(locker.getLevel(), locker.getBlockPos());
        locker.entry().setPassword(password);
        if (service.engine().node(pos) == null) return;
        if (password == null) service.engine().setDevicePassword(pos, null);
        // The very same salt and hash, so that a later look at the block changes nothing and locks nobody out.
        else adoptPassword(pos);
    }

    /** A password set before {@code unlock} took it. */
    private void adoptPassword(NodePos pos) {
        var entry = data().find(pos);
        if (entry != null && entry.passwordHash() != null && service.engine().node(pos) != null) {
            service.engine().adoptDevicePassword(pos, entry.passwordSalt(), entry.passwordHash());
        }
    }

    /** The network forgets the node, which takes the port and the host with it. */
    public void blockRemoved(NodePos pos) {
        attached.remove(pos);
    }

    public void tick() {
        if (restored) return;
        restored = true;
        for (var node : service.engine().nodesOfKind(NodeKind.LOCKER)) blockPresent(node.pos());
    }

    private Lockers.Handler handler(NodePos pos) {
        return new Lockers.Handler() {
            @Override
            public String key() {
                var entry = data().find(pos);
                return entry == null ? "" : entry.key;
            }

            @Override
            public void call(String body, Consumer<String> reply) {
                service.server().execute(() -> {
                    var entry = data().find(pos);
                    if (entry != null) reply.accept(LockerCommands.run(entry, body, RANDOM));
                });
            }
        };
    }

    /** The key, made on first asking. */
    public String key(LockerBlockEntity locker) {
        var entry = locker.entry();
        if (entry.key.isEmpty()) newKey(locker);
        return entry.key;
    }

    public void newKey(LockerBlockEntity locker) {
        var entry = locker.entry();
        entry.key = LockerKey.generate();
        entry.changed();
    }

    /** The address the locker answers on, or "" while it has none. */
    public String address(NodePos pos) {
        if (service.engine().node(pos) == null) return "";
        var engine = service.engine();
        var host = engine.builtinHost(pos);
        return engine.locked(() -> {
            for (var info : host.interfaces()) {
                if (info.up() && info.address() != null) return info.address().address().toString();
            }
            return "";
        });
    }

    public boolean online(NodePos pos) {
        return !address(pos).isEmpty();
    }

    // ---- Wi-Fi ----

    private void wireless(LockerBlockEntity locker) {
        var pos = Positions.node(locker.getLevel(), locker.getBlockPos());
        var entry = locker.entry();
        if (entry.wifiDevice == 0) {
            entry.wifiDevice = service.engine().newDeviceId().value();
            entry.changed();
        }
        service.engine().attachWireless(host(pos), WLAN, new DeviceId(entry.wifiDevice), pos);
    }

    /** The networks in range of the locker. */
    public List<WirelessNetwork> survey(LockerBlockEntity locker) {
        wireless(locker);
        var pos = Positions.node(locker.getLevel(), locker.getBlockPos());
        return new ArrayList<>(service.engine().surveyWireless(host(pos), WLAN));
    }

    public void join(LockerBlockEntity locker, String ssid, String kind, String owner, String key) {
        wireless(locker);
        var pos = Positions.node(locker.getLevel(), locker.getBlockPos());
        var entry = locker.entry();
        entry.wifiKey = service.engine().joinWireless(host(pos), WLAN, ssid, kind, owner, key);
        entry.ssid = ssid;
        entry.wifiKind = kind;
        entry.wifiOwner = owner;
        entry.changed();
    }

    /** Forgets the Wi-Fi network. */
    public void leave(NodePos pos) {
        var entry = data().find(pos);
        if (entry == null || entry.wifiDevice == 0) return;
        if (attached.contains(pos)) service.engine().detachNic(host(pos), WLAN);
        entry.wifiDevice = 0;
        entry.ssid = entry.wifiKey = entry.wifiKind = entry.wifiOwner = "";
        entry.changed();
    }

    public String ssid(LockerBlockEntity locker) {
        return locker.entry().ssid;
    }

}
