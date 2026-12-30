package dev.trunkline.mod.peripheral;

import dan200.computercraft.api.lua.IArguments;
import dan200.computercraft.api.lua.LuaException;
import dan200.computercraft.api.lua.LuaFunction;
import dan200.computercraft.api.peripheral.IComputerAccess;
import dev.trunkline.core.LuaValues;
import dev.trunkline.core.engine.NetEngine;
import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.graph.NodeKind;
import dev.trunkline.core.graph.NodePos;
import dev.trunkline.mod.block.DeviceBlockEntity;
import dev.trunkline.mod.block.DeviceSettings;
import dev.trunkline.mod.gui.Permissions;
import dev.trunkline.mod.net.BackbonePairing;
import dev.trunkline.mod.net.NetworkService;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * A backbone terminal. A program may pair it only with proof for both ends: this one unlocked, and the other end's
 * password in the call.
 */
final class BackbonePeripheral extends StationPeripheral {
    private final ProgramAccess budget = new ProgramAccess();

    BackbonePeripheral(DeviceBlockEntity entity) {
        super(entity);
    }

    @Override
    protected void status(NetworkService service, NetEngine engine, Map<String, Object> out) {
        super.status(service, engine, out);
        var mode = engine.locked(() -> engine.backboneBudget().mode());
        out.put("enabled", engine.limits().backboneEnabled);
        out.put("mode", mode.name().toLowerCase(Locale.ROOT));
        var node = engine.node(pos);
        var pair = node == null ? "" : node.attribute(DeviceSettings.PAIR);
        out.put("paired", !pair.isEmpty());
        if (!pair.isEmpty()) {
            out.put("partner", pair);
            var other = engine.node(NodePos.parse(pair));
            out.put("present", other != null && other.kind() == NodeKind.BACKBONE
                    && other.attribute(DeviceSettings.PAIR).equals(pos.toString()));
            // Why a link made under another mode carries nothing now.
            if (!engine.locked(() -> engine.backboneBudget().allows(pos, NodePos.parse(pair)))) {
                out.put("reason", "this server links only different dimensions");
            }
        }
    }

    @Override
    protected void redact(Map<String, Object> out) {
        out.remove("partner");
        out.remove("present");
        out.remove("reason");
    }

    /** The other terminals of the owner of this one, in pages. */
    @LuaFunction(mainThread = true)
    public final Object[] terminals(IComputerAccess computer, IArguments args) throws LuaException {
        int page = args.optInt(0, 1);
        var rows = new ArrayList<Map<String, Object>>();
        var refused = reply((service, engine) -> {
            ProgramAccess.requireManage(engine, computer.getID(), pos, "terminal");
            var owner = Permissions.owner(service, pos);
            for (var spec : engine.nodesOfKind(NodeKind.BACKBONE)) {
                if (spec.pos().equals(pos) || owner == null
                        || !owner.equals(Permissions.owner(service, spec.pos()))) {
                    continue;
                }
                var row = new LinkedHashMap<String, Object>();
                row.put("position", spec.pos().toString());
                var link = spec.attribute(DeviceSettings.PAIR);
                row.put("paired", !link.isEmpty());
                if (!link.isEmpty()) row.put("partner", link);
                row.put("hasPassword", engine.hasDevicePassword(spec.pos()));
                if (spec.pos().dim().equals(pos.dim())) row.put("distance", Math.round(spec.pos().distance(pos)));
                rows.add(row);
            }
            rows.sort(java.util.Comparator.comparing(r -> (String) r.get("position")));
            return null;
        });
        return refused != null ? refused : one(LuaValues.fresh(ProgramAccess.page("terminals", rows, page)));
    }

    /** {@code pair(position, password)}: with the other terminal at that position, by its password. */
    @LuaFunction(mainThread = true)
    public final Object[] pair(IComputerAccess computer, IArguments args) throws LuaException {
        var where = args.getString(0);
        var buffer = args.getBytes(1);
        var password = new byte[buffer.remaining()];
        buffer.duplicate().get(password);
        return reply((service, engine) -> {
            ProgramAccess.requireManage(engine, computer.getID(), pos, "terminal");
            budget.spend();
            NodePos other;
            try {
                other = NodePos.parse(where);
            } catch (RuntimeException e) {
                throw new NetException("invalid", "give the other terminal's position, as terminals() does");
            }
            var node = engine.node(other);
            if (node == null || node.kind() != NodeKind.BACKBONE) {
                throw new NetException("not_found", "there is no backbone terminal at " + where);
            }
            if (!engine.hasDevicePassword(other)) {
                throw new NetException("denied", "the other terminal has no password, so only a player can pair it: "
                        + "set one on it first");
            }
            if (!engine.unlockDevice(computer.getID(), other, password)) {
                throw new NetException("denied", "wrong password for the other terminal");
            }
            BackbonePairing.check(service, pos, other);
            BackbonePairing.link(service, pos, other);
            return one(true);
        });
    }

    /** Ends the link at both ends. */
    @LuaFunction(mainThread = true)
    public final Object[] unpair(IComputerAccess computer) throws LuaException {
        return reply((service, engine) -> {
            ProgramAccess.requireManage(engine, computer.getID(), pos, "terminal");
            budget.spend();
            var node = engine.node(pos);
            if (node == null || node.attribute(DeviceSettings.PAIR).isEmpty()) {
                throw new NetException("not_found", "this terminal is not paired");
            }
            BackbonePairing.unlink(service, pos);
            return one(true);
        });
    }
}
