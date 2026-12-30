package dev.trunkline.mod.peripheral;

import dan200.computercraft.api.lua.IArguments;
import dan200.computercraft.api.lua.LuaException;
import dan200.computercraft.api.lua.LuaFunction;
import dan200.computercraft.api.peripheral.IComputerAccess;
import dev.trunkline.core.addr.DeviceId;
import dev.trunkline.core.engine.NetEngine;
import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.graph.Face;
import dev.trunkline.mod.block.DeviceBlockEntity;
import dev.trunkline.mod.block.DeviceSettings;
import dev.trunkline.mod.device.DeviceNames;
import dev.trunkline.mod.gui.screen.SwitchScreen;
import dev.trunkline.mod.net.NetworkService;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * A switch. It can hold new devices back until somebody lets them in: all of that needs the device unlocked.
 * A waiting device comes as {@code trunkline_device} with the action {@code waiting}.
 */
final class SwitchPeripheral extends StationPeripheral {
    SwitchPeripheral(DeviceBlockEntity entity) {
        super(entity);
    }

    @Override
    protected void status(NetworkService service, NetEngine engine, Map<String, Object> out) {
        super.status(service, engine, out);
        var node = engine.node(pos);
        var tier = node == null ? "" : node.attribute(DeviceSettings.TIER);
        out.put("tier", tier.isEmpty() ? "standard" : tier);
    }

    @Override
    protected void facts(NetworkService service, NetEngine engine, IComputerAccess computer, Map<String, Object> out) {
        if (engine.isUnlocked(computer.getID(), pos)) out.put("approval", engine.approval(pos));
    }

    @Override
    protected Set<String> keys() {
        return Set.of("approval");
    }

    /** On lets in everything connected now; what comes after waits. */
    @Override
    protected Setting settings(Map<?, ?> table) throws LuaException {
        var approval = table.containsKey("approval") ? bool(table, "approval") : null;
        return (service, engine, computer) -> {
            if (approval == null) return () -> {
            };
            requireUnlocked(engine, computer);
            return () -> engine.setApproval(pos, approval);
        };
    }

    /** What is beside each side. */
    @LuaFunction
    public final Object[] ports(IComputerAccess computer) throws LuaException {
        return reply((service, engine) -> {
            requireLook(engine, computer);
            var node = engine.node(pos);
            var out = new ArrayList<Map<String, Object>>();
            for (var face : Face.values()) {
                var spec = engine.node(pos.offset(face));
                boolean joined = spec != null && node != null && node.open(face) && spec.open(face.opposite());
                out.add(Map.of("side", face.name().toLowerCase(Locale.ROOT), "attached",
                        joined ? SwitchScreen.attached(spec.kind()).name().toLowerCase(Locale.ROOT) : "nothing"));
            }
            return one(out);
        });
    }

    /**
     * The devices on the switch's network; with the switch unlocked also those waiting for approval and those let in
     * which are away, each with {@code approved} while approval is on.
     */
    private Map<DeviceId, Map<String, Object>> rows(NetworkService service, NetEngine engine,
            IComputerAccess computer) {
        var labels = DeviceLabels.read(engine, pos);
        var segment = engine.segmentOf(pos);
        var out = new LinkedHashMap<DeviceId, Map<String, Object>>();
        for (var device : segment.devices()) {
            var name = labels.getOrDefault(device.id(), segment.names().getOrDefault(device.id(), ""));
            var row = DeviceTables.row(SwitchScreen.row(service, device, name, "", false,
                    at -> DeviceNames.heard(service, computer.getID(), at)), -1);
            row.put("state", "open");
            out.put(device.id(), row);
        }
        if (!engine.isUnlocked(computer.getID(), pos)) return out;
        boolean approval = engine.approval(pos);
        var approved = engine.approved(pos);
        for (var id : approved) {
            out.computeIfAbsent(id, k -> away(service, engine, computer, k, labels.getOrDefault(k, "")));
        }
        for (var waiting : SwitchScreen.waiting(service, pos,
                at -> DeviceNames.heard(service, computer.getID(), at))) {
            var id = DeviceId.parse(waiting.id());
            var row = out.computeIfAbsent(id, k -> {
                var table = new LinkedHashMap<String, Object>();
                table.put("deviceId", waiting.id());
                table.put("online", true);
                table.put("attached", true);
                table.put("blocked", false);
                return table;
            });
            row.put("kind", waiting.kind().toLowerCase(Locale.ROOT));
            var name = labels.getOrDefault(id, waiting.name());
            if (!name.isEmpty()) row.put("name", name);
            row.put("seconds", waiting.seconds());
            row.put("state", "waiting");
        }
        if (approval) out.forEach((id, row) -> row.put("approved", approved.contains(id)));
        return out;
    }

    private Map<String, Object> away(NetworkService service, NetEngine engine, IComputerAccess computer, DeviceId id,
            String label) {
        var row = new LinkedHashMap<String, Object>();
        row.put("deviceId", id.toString());
        row.put("kind", "away");
        var name = label.isEmpty() ? DeviceNames.heard(service, computer.getID(), engine.blockOf(id)) : label;
        if (!name.isEmpty()) row.put("name", name);
        row.put("online", false);
        row.put("attached", false);
        row.put("blocked", false);
        row.put("state", "open");
        return row;
    }

    /** {@code devices({only = "waiting"|"online", page = })}: 64 to a page. */
    @LuaFunction(mainThread = true)
    public final Object[] devices(IComputerAccess computer, IArguments args) throws LuaException {
        Map<?, ?> options = args.optTable(0).orElse(Map.of());
        for (var key : options.keySet()) {
            if (!("only".equals(key) || "page".equals(key))) throw new LuaException("unknown field " + key);
        }
        var only = options.containsKey("only") ? string(options, "only") : "all";
        int page = page(options);
        return reply((service, engine) -> {
            requireRead(engine, computer);
            if (only.equals("waiting")) requireUnlocked(engine, computer);
            var rows = rows(service, engine, computer).values();
            List<Map<String, Object>> chosen = switch (only) {
                case "all" -> List.copyOf(rows);
                case "online" -> rows.stream().filter(r -> Boolean.TRUE.equals(r.get("online"))).toList();
                case "waiting" -> rows.stream().filter(r -> "waiting".equals(r.get("state"))).toList();
                default -> throw new NetException("invalid", "only is waiting or online");
            };
            return one(DeviceTables.page(chosen, page));
        });
    }

    static int page(Map<?, ?> options) throws LuaException {
        var value = options.get("page");
        if (value == null) return 1;
        if (value instanceof Double d && d == Math.rint(d) && d >= 0) return (int) Math.min(Integer.MAX_VALUE, d);
        throw new NetException("invalid", "page is a whole number");
    }

    /** {@code device(idOrAddress)} */
    @LuaFunction(mainThread = true)
    public final Object[] device(IComputerAccess computer, String idOrAddress) throws LuaException {
        return reply((service, engine) -> {
            var rows = rows(service, engine, computer);
            var row = idOrAddress.indexOf('.') >= 0
                    ? rows.values().stream().filter(r -> idOrAddress.equals(r.get("address"))).findFirst().orElse(null)
                    : rows.get(DeviceId.parse(idOrAddress));
            if (row == null || !itself(engine, computer, DeviceId.parse((String) row.get("deviceId")))) {
                requireRead(engine, computer);
            }
            if (row == null) throw new NetException("not_found", "the switch knows no such device");
            return one(row);
        });
    }

    /**
     * {@code setDevice(deviceId, {approved=, name=}|false)}: lets a device in or out and names it in this switch's
     * lists. {@code false} takes approval back and forgets the name.
     */
    @LuaFunction(mainThread = true)
    public final Object[] setDevice(IComputerAccess computer, IArguments args) throws LuaException {
        var deviceId = args.getString(0);
        boolean forget = Boolean.FALSE.equals(args.get(1));
        Map<?, ?> table = forget ? Map.of() : args.getTable(1);
        for (var key : table.keySet()) {
            if (!("approved".equals(key) || "name".equals(key))) throw new LuaException("unknown field " + key);
        }
        var approved = table.containsKey("approved") ? bool(table, "approved") : null;
        var name = table.containsKey("name") ? string(table, "name") : null;
        return reply((service, engine) -> {
            requireUnlocked(engine, computer);
            var id = DeviceId.parse(deviceId);
            var checked = name == null ? null : DeviceLabels.check(engine, pos, id, name);
            if (approved != null && !engine.approval(pos)) {
                throw new NetException("invalid", "approval is off here; set approval = true first");
            }
            boolean known = engine.approved(pos).contains(id)
                    || engine.waiting(pos).stream().anyMatch(w -> w.id().equals(id));
            boolean named = DeviceLabels.read(engine, pos).containsKey(id);
            if (forget && !known && !named) {
                throw new NetException("not_found", "the switch keeps nothing about that device");
            }
            budget(engine, computer);
            if (forget) {
                if (known) engine.refuse(pos, id);
                if (named) DeviceLabels.write(service, pos, id, "");
                return one(true);
            }
            if (Boolean.TRUE.equals(approved)) engine.approve(pos, id);
            if (Boolean.FALSE.equals(approved)) engine.refuse(pos, id);
            if (checked != null) DeviceLabels.write(service, pos, id, checked);
            var row = rows(service, engine, computer).get(id);
            return one(row == null ? away(service, engine, computer, id, "") : row);
        });
    }
}
