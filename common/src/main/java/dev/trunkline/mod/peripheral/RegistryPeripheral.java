package dev.trunkline.mod.peripheral;

import dan200.computercraft.api.lua.IArguments;
import dan200.computercraft.api.lua.LuaException;
import dan200.computercraft.api.lua.LuaFunction;
import dan200.computercraft.api.peripheral.IComputerAccess;
import dev.trunkline.core.LuaValues;
import dev.trunkline.core.addr.Cidr;
import dev.trunkline.core.engine.NetEngine;
import dev.trunkline.mod.block.DeviceBlockEntity;
import dev.trunkline.mod.gui.Permissions;
import dev.trunkline.mod.net.NetworkService;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

final class RegistryPeripheral extends StationPeripheral {
    RegistryPeripheral(DeviceBlockEntity entity) {
        super(entity);
    }

    @Override
    protected void status(NetworkService service, NetEngine engine, Map<String, Object> out) {
        super.status(service, engine, out);
        out.put("domains", engine.locked(() -> engine.registry().domains().size()));
    }

    @Override
    protected Map<String, Object> counters(NetworkService service, NetEngine engine) {
        deviceId(service, engine);
        long[] sum = new long[5];
        for (var i : engine.builtinHost(pos).interfaces()) {
            sum[0] += i.rxPackets();
            sum[1] += i.txPackets();
            sum[2] += i.rxBytes();
            sum[3] += i.txBytes();
            sum[4] += i.drops();
        }
        return traffic(sum[0], sum[1], sum[2], sum[3], sum[4]);
    }

    /** The endings names can be registered under. */
    @Override
    protected void facts(NetworkService service, NetEngine engine, IComputerAccess computer, Map<String, Object> out) {
        if (mayLook(engine, computer)) out.put("endings", engine.locked(() -> List.copyOf(engine.registry().tlds)));
    }

    /** The providers and their address blocks, which the screen shows to everybody, in pages. */
    @LuaFunction(mainThread = true)
    public final Object[] providers(IComputerAccess computer, IArguments args) throws LuaException {
        int page = args.optInt(0, 1);
        var rows = new ArrayList<Map<String, Object>>();
        var refused = reply((service, engine) -> {
            requireLook(engine, computer);
            for (var each : engine.locked(() -> engine.registry().providers().providers())) {
                var row = new LinkedHashMap<String, Object>();
                row.put("asn", each.asn());
                row.put("name", each.name());
                row.put("prefixes", each.prefixes().stream().map(Cidr::toString).toList());
                row.put("retired", each.retired());
                rows.add(row);
            }
            return null;
        });
        return refused != null ? refused : one(LuaValues.fresh(ProgramAccess.page("providers", rows, page)));
    }

    /**
     * The names of the owner of this block, as the owner sees them on its screen, in pages. All names are for
     * operators at the screen only.
     */
    @LuaFunction(mainThread = true)
    public final Object[] names(IComputerAccess computer, IArguments args) throws LuaException {
        int page = args.optInt(0, 1);
        var rows = new ArrayList<Map<String, Object>>();
        var refused = reply((service, engine) -> {
            ProgramAccess.requireManage(engine, computer.getID(), pos, "registry node");
            var owner = Permissions.owner(service, pos);
            if (owner == null) return null;
            var id = owner.toString();
            for (var each : engine.locked(() -> engine.registry().listings(engine.now()))) {
                if (!each.player().equals(id)) continue;
                var row = new LinkedHashMap<String, Object>();
                row.put("name", each.name());
                row.put("secondsLeft", each.secondsLeft());
                row.put("address", each.address());
                row.put("records", each.records());
                row.put("delegated", each.delegated());
                rows.add(row);
            }
            return null;
        });
        return refused != null ? refused : one(LuaValues.fresh(ProgramAccess.page("names", rows, page)));
    }
}
