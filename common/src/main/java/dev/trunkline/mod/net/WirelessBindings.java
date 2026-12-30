package dev.trunkline.mod.net;

import dev.trunkline.core.addr.DeviceId;
import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.graph.NodePos;
import dev.trunkline.core.host.InterfaceInfo;
import java.util.HashMap;
import java.util.Map;
import java.util.stream.Collectors;

/** Which computer each wireless upgrade belongs to, and what its interface is called there. Thread safe. */
public final class WirelessBindings {
    private record Binding(int computerId, String interfaceName) {
    }

    private final NetworkService service;
    private final Map<DeviceId, Binding> devices = new HashMap<>();

    WirelessBindings(NetworkService service) {
        this.service = service;
    }

    /** Whether another computer is using this device id, as happens with copied items. */
    public synchronized boolean inUseElsewhere(DeviceId device, int computerId) {
        var binding = devices.get(device);
        return binding != null && binding.computerId() != computerId;
    }

    /** {@code owner}: the player the computer belongs to, or "". */
    public synchronized void attach(int computerId, DeviceId device, NodePos position, String owner) {
        var engine = service.engine();
        try {
            var name = engine.locked(() -> {
                var used = engine.host(computerId).interfaces().stream()
                        .filter(i -> !i.deviceId().equals(device)).map(InterfaceInfo::name)
                        .collect(Collectors.toSet());
                var existing = devices.get(device);
                String chosen = existing != null && existing.computerId() == computerId ? existing.interfaceName() : null;
                for (int index = 0; chosen == null; index++) {
                    if (!used.contains("wlan" + index)) chosen = "wlan" + index;
                }
                engine.attachWireless(computerId, chosen, device, position, owner);
                return chosen;
            });
            devices.put(device, new Binding(computerId, name));
        } catch (NetException e) {
            // The computer has too many interfaces: the upgrade stays without one.
        }
    }

    /** The computer of an attached card is {@code owner}'s from now on. */
    public synchronized void owner(int computerId, DeviceId device, String owner) {
        var binding = devices.get(device);
        if (binding != null && binding.computerId() == computerId) {
            service.engine().setWirelessOwner(computerId, binding.interfaceName(), owner);
        }
    }

    public synchronized void detach(int computerId, DeviceId device) {
        var binding = devices.get(device);
        if (binding == null || binding.computerId() != computerId) return;
        devices.remove(device);
        service.engine().detachNic(computerId, binding.interfaceName());
    }

    public synchronized void move(int computerId, DeviceId device, NodePos position) {
        var binding = devices.get(device);
        if (binding == null || binding.computerId() != computerId) return;
        try {
            service.engine().moveWireless(computerId, binding.interfaceName(), position);
        } catch (NetException e) {
            devices.remove(device); // the interface is gone
        }
    }

    /** The interface name, or null if the device is not attached to that computer. */
    public synchronized String interfaceName(int computerId, DeviceId device) {
        var binding = devices.get(device);
        return binding == null || binding.computerId() != computerId ? null : binding.interfaceName();
    }
}
