package dev.trunkline.mod.peripheral;

import dan200.computercraft.api.peripheral.IComputerAccess;
import dev.trunkline.core.engine.Check;
import dev.trunkline.core.engine.NetEngine;
import dev.trunkline.core.engine.NetException;
import dev.trunkline.mod.block.DeviceBlockEntity;
import dev.trunkline.mod.gui.services.RackScreen;
import dev.trunkline.mod.net.NetworkService;
import dev.trunkline.mod.rack.RackManager;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** The server rack is not a network node; it reports whether it is keeping its chunk running. */
final class RackPeripheral extends StationPeripheral {
    RackPeripheral(DeviceBlockEntity entity) {
        super(entity);
    }

    /** A rack has no password, so there is nothing to unlock. */
    @Override
    protected void requireUnlocked(NetEngine engine, IComputerAccess computer) {
    }

    private RackManager.Rack rack(NetworkService service) {
        var rack = service.racks().get(pos);
        if (rack == null) throw new NetException("not_found", "the rack is not registered");
        return rack;
    }

    @Override
    protected String deviceId(NetworkService service, NetEngine engine) {
        return rack(service).device().toString();
    }

    @Override
    protected void status(NetworkService service, NetEngine engine, Map<String, Object> out) {
        var rack = rack(service);
        out.put("active", rack.active());
        out.put("detail", rack.status());
    }

    @Override
    protected Map<String, Object> counters(NetworkService service, NetEngine engine) {
        return Map.of("loadedTicks", rack(service).loadedTicks());
    }

    @Override
    protected List<Check> checks(NetworkService service, NetEngine engine) {
        var rack = rack(service);
        return List.of(new Check("rack", rack.active(), rack.status()));
    }

    /**
     * The counts and limits of the rack's screen. A rack has no password, so a program has no proof to give and
     * gets no list of what is in the chunk.
     */
    @Override
    protected void facts(NetworkService service, NetEngine engine, IComputerAccess computer, Map<String, Object> out) {
        var rack = rack(service);
        var contents = RackScreen.contents(service, pos);
        out.put("enabled", rack.enabled());
        out.put("loadedSeconds", rack.loadedTicks() / 20);
        out.put("interfaces", contents.interfaces());
        out.put("maxInterfaces", rack.maxInterfaces());
        int owned = RackScreen.owned(service, rack);
        if (owned >= 0) {
            out.put("owned", owned);
            out.put("maxPerPlayer", service.config().racks.maxPerPlayer);
        }
    }
}
