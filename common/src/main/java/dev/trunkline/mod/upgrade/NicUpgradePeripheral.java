package dev.trunkline.mod.upgrade;

import dan200.computercraft.api.lua.LuaFunction;
import dan200.computercraft.api.peripheral.IComputerAccess;
import dan200.computercraft.api.peripheral.IPeripheral;
import dev.trunkline.core.addr.DeviceId;
import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.graph.NodePos;
import dev.trunkline.core.host.InterfaceInfo;
import dev.trunkline.mod.net.NetworkService;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * The wireless network card of a pocket computer or turtle ({@code trunkline_nic}): attaching it gives the
 * computer a wireless interface. The upgrade moves the radio from the server thread.
 */
public final class NicUpgradePeripheral implements IPeripheral {
    private final DeviceId stored;
    private volatile DeviceId device;
    private volatile NodePos position;
    private volatile IComputerAccess computer;
    /** The turtle's player, or who holds the pocket computer now; "" for nobody. Asked when the computer attaches. */
    private volatile Supplier<String> owner;

    NicUpgradePeripheral(DeviceId device, NodePos position, Supplier<String> owner) {
        this.owner = owner;
        this.stored = device;
        this.device = device;
        this.position = position;
    }

    /** The id to keep on the item: it differs from the stored one only if a copy of the item was in use. */
    DeviceId device() {
        return device;
    }

    /**
     * Who holds it now, "" for nobody. Another player takes the computer over at once; laid down it stays with who
     * had it last.
     */
    void heldBy(String player) {
        if (player.isEmpty() || player.equals(owner.get())) return;
        owner = () -> player;
        var service = NetworkService.current();
        var attached = computer;
        if (service != null && service.engine() != null && attached != null) {
            service.wireless().owner(attached.getID(), device, player);
        }
    }

    void moved(NodePos next) {
        if (next.equals(position)) return;
        position = next;
        var service = NetworkService.current();
        var attached = computer;
        if (service != null && service.engine() != null && attached != null) {
            service.wireless().move(attached.getID(), device, next);
        }
    }

    @Override
    public String getType() {
        return "trunkline_nic";
    }

    @Override
    public void attach(IComputerAccess access) {
        computer = access;
        var service = NetworkService.current();
        if (service == null || service.engine() == null) return;
        if (service.wireless().inUseElsewhere(device, access.getID())) device = service.engine().newDeviceId();
        service.wireless().attach(access.getID(), device, position, owner.get());
    }

    @Override
    public void detach(IComputerAccess access) {
        var service = NetworkService.current();
        if (service != null && service.engine() != null) service.wireless().detach(access.getID(), device);
        computer = null;
    }

    @Override
    public boolean equals(IPeripheral other) {
        return other == this || other instanceof NicUpgradePeripheral nic && nic.stored.equals(stored);
    }

    private InterfaceInfo info(IComputerAccess access, DeviceId device) {
        var service = NetworkService.current();
        if (service == null || service.engine() == null) return null;
        var name = service.wireless().interfaceName(access.getID(), device);
        if (name == null) return null;
        return service.engine().host(access.getID()).interfaces().stream()
                .filter(i -> i.name().equals(name)).findFirst().orElse(null);
    }

    /** {@code type, deviceId, linked, interface?, address?, reason?, counters}. */
    @LuaFunction
    public final Map<String, Object> info(IComputerAccess access) {
        var out = new LinkedHashMap<String, Object>();
        out.put("type", getType());
        out.put("deviceId", device.toString());
        var info = info(access, device);
        out.put("linked", info != null && info.up());
        if (info != null) {
            out.put("interface", info.name());
            if (info.address() != null) out.put("address", info.address().address().toString());
            if (info.reason() != null) out.put("reason", info.reason());
        }
        var counters = new LinkedHashMap<String, Object>();
        counters.put("rxPackets", info == null ? 0 : info.rxPackets());
        counters.put("txPackets", info == null ? 0 : info.txPackets());
        counters.put("rxBytes", info == null ? 0 : info.rxBytes());
        counters.put("txBytes", info == null ? 0 : info.txBytes());
        counters.put("drops", info == null ? 0 : info.drops());
        out.put("counters", counters);
        return out;
    }

    @LuaFunction
    public final List<Map<String, Object>> diagnose(IComputerAccess access) {
        var out = new ArrayList<Map<String, Object>>();
        var info = info(access, device);
        out.add(check("interface", info != null, info != null ? info.name() : "no interface"));
        if (info == null) return out;
        String range;
        try {
            var service = NetworkService.current();
            var networks = service.engine().host(access.getID()).networks(info.name());
            range = networks.size() + " network(s) in range";
            out.add(check("range", !networks.isEmpty(), range));
        } catch (NetException e) {
            out.add(check("range", false, e.getMessage()));
        }
        out.add(check("link", info.up(), info.up() ? "associated"
                : "not associated; move closer to an access point, or join with the right key"));
        out.add(check("address", info.address() != null,
                info.address() != null ? info.address().toString() : String.valueOf(info.reason())));
        return out;
    }

    private static Map<String, Object> check(String name, boolean ok, String detail) {
        return Map.of("check", name, "ok", ok, "detail", detail);
    }
}
