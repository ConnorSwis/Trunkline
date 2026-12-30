package dev.trunkline.mod.net;

import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.graph.NodePos;
import dev.trunkline.core.router.RouterRole;
import dev.trunkline.mod.block.DeviceSettings;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;

/**
 * "Managed by provider": the switch of a home router and its home password. The caller has checked who is asking.
 * Server thread only.
 */
public final class Managed {
    private Managed() {
    }

    /** {@code password} may be empty if the router has a home password already, and counts only for switching on. */
    public static void set(NetworkService service, NodePos pos, boolean on, String password) {
        var engine = service.engine();
        var node = engine.node(pos);
        if (node == null || RouterRole.of(node) != RouterRole.HOME) {
            throw new NetException("invalid", "only a home router can be managed");
        }
        if (on) {
            if (!password.isEmpty()) setHomePassword(service, pos, password, true);
            if (engine.homePasswordStamp(pos) == null) {
                throw new NetException("invalid", "set a home password for the customer");
            }
        }
        var changes = new HashMap<String, String>();
        changes.put(DeviceSettings.MANAGED, on ? "true" : null);
        // Switching it off leaves the protection as it is; the owner turns that off by itself.
        if (on) changes.put(DeviceSettings.KEEP, "true");
        service.changeSettings(pos, changes);
        if (!on) engine.setHomePassword(pos, null);
        service.settingsChanged();
    }

    /**
     * Sets or, with "", removes the device password, for whoever manages the device. A managed router's two
     * passwords are never the same.
     */
    public static void setDevicePassword(NetworkService service, NodePos pos, String password) {
        var engine = service.engine();
        var bytes = password.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > 0 && engine.managed(pos) && engine.checkHomePassword(pos, bytes)) {
            throw new NetException("invalid", "use another one than the home password");
        }
        engine.setDevicePassword(pos, bytes.length == 0 ? null : bytes);
    }

    /**
     * {@code check}: refused if it is the device password, which only somebody with management may be told, or the
     * home password could be used to guess the device password.
     */
    public static void setHomePassword(NetworkService service, NodePos pos, String password, boolean check) {
        var engine = service.engine();
        var node = engine.node(pos);
        if (node == null || RouterRole.of(node) != RouterRole.HOME) {
            throw new NetException("invalid", "only a home router has a home password");
        }
        var bytes = password.getBytes(StandardCharsets.UTF_8);
        if (bytes.length == 0) throw new NetException("invalid", "the home password cannot be empty");
        if (check && engine.checkDevicePassword(pos, bytes)) {
            throw new NetException("invalid", "use another one than the device password");
        }
        engine.setHomePassword(pos, bytes);
        service.settingsChanged();
    }
}
