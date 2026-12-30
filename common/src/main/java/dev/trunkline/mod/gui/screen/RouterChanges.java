package dev.trunkline.mod.gui.screen;

import dev.trunkline.core.addr.DeviceId;
import dev.trunkline.core.addr.Ip4;
import dev.trunkline.core.graph.NodePos;
import dev.trunkline.core.router.PortConfig;
import dev.trunkline.core.service.CustomerBook;
import dev.trunkline.mod.net.NetworkService;
import java.util.HashSet;

/**
 * The changes of a router which take more than one engine call, made one way for its screen and for programs.
 * The caller has checked who is asking.
 */
public final class RouterChanges {
    private RouterChanges() {
    }

    /**
     * Name, reserved address and block of a device in one step, all or nothing. A null argument leaves that as it
     * is; an empty name or address removes it.
     */
    public static void saveDevice(NetworkService service, NodePos pos, DeviceId id, String name, String reserved,
            Boolean blocked) {
        var change = new CustomerBook.Change();
        if (name != null) change.name(name);
        if (reserved != null) change.address(reserved.isEmpty() ? null : Ip4.parse(reserved));
        if (blocked != null) change.blocked(blocked);
        service.engine().router(pos).change(id, change);
    }

    /** Takes away what the screen's list of devices shows of one: its name, reservation and block. */
    public static void forgetDevice(NetworkService service, NodePos pos, DeviceId id) {
        saveDevice(service, pos, id, "", "", false);
    }

    /** A port back to what a new router has, without a name. */
    public static void resetPort(NetworkService service, NodePos pos, int side) {
        var engine = service.engine();
        engine.locked(() -> {
            engine.router(pos).setPort(side, PortConfig.DEFAULT);
            engine.router(pos).setPortName(side, "");
            return null;
        });
    }

    /** Gives a computer what it asks for, or turns the request down. False if it asks for nothing. */
    public static boolean answer(NetworkService service, NodePos pos, int computer, boolean allow) {
        var engine = service.engine();
        boolean found = engine.locked(() -> {
            var id = engine.router(pos).deviceId();
            var asked = engine.rights().requests(id).stream().filter(e -> e.computer() == computer).findFirst()
                    .orElse(null);
            if (asked == null) return false;
            var rights = new HashSet<>(engine.rights().of(id, computer));
            if (allow) {
                rights.addAll(asked.rights());
                engine.rights().set(id, computer, rights);
            } else {
                engine.rights().clear(id, computer);
                if (!rights.isEmpty()) engine.rights().set(id, computer, rights);
            }
            return true;
        });
        if (found) service.settingsChanged();
        return found;
    }

    /** Takes a computer's rights and request away. */
    public static void removeComputer(NetworkService service, NodePos pos, int computer) {
        var engine = service.engine();
        engine.locked(() -> {
            engine.rights().clear(engine.router(pos).deviceId(), computer);
            return null;
        });
        service.settingsChanged();
    }
}
