package dev.trunkline.testing;

import dan200.computercraft.api.lua.IArguments;
import dan200.computercraft.api.lua.LuaException;
import dan200.computercraft.api.lua.LuaFunction;
import dan200.computercraft.api.peripheral.IComputerAccess;
import dan200.computercraft.api.peripheral.IPeripheral;
import dev.trunkline.core.addr.DeviceId;
import dev.trunkline.core.addr.Ip4;
import dev.trunkline.core.engine.NetEngine;
import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.graph.NodeKind;
import dev.trunkline.core.graph.NodePos;
import dev.trunkline.core.service.CustomerBook;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The part of the router peripheral which the provider tutorial uses, on the real engine: {@code device},
 * {@code devices}, {@code setDevice} and {@code requestAccess}, with the names and shapes of
 * docs/api/peripheral-router.lua. The mod's own peripheral needs a world. Unknown fields are refused.
 */
public final class GuideRouter implements IPeripheral {
    private final NetEngine engine;
    private final NodePos pos;
    /** Computers the owner pressed Allow for, and those which asked. */
    private final Set<Integer> allowed = new HashSet<>();
    private final Set<Integer> asked = new HashSet<>();

    GuideRouter(NetEngine engine, NodePos pos) {
        this.engine = engine;
        this.pos = pos;
    }

    @Override
    public String getType() {
        return "trunkline_router";
    }

    @Override
    public boolean equals(IPeripheral other) {
        return this == other;
    }

    synchronized boolean asked(int computer) {
        return asked.contains(computer);
    }

    /** The owner presses Allow on the router's screen, page Computers. */
    synchronized void allow(int computer) {
        if (asked.contains(computer)) allowed.add(computer);
    }

    @LuaFunction
    public final synchronized Object[] requestAccess(IComputerAccess computer, IArguments args) throws LuaException {
        args.getString(0);
        for (var right : args.getTable(1).values()) {
            if (!Set.of("lines", "routes", "settings").contains(right)) throw new LuaException("no such right");
        }
        asked.add(computer.getID());
        return new Object[] { true };
    }

    private Map<DeviceId, Map<String, Object>> rows() {
        return engine.locked(() -> {
            var router = engine.router(pos);
            var out = new LinkedHashMap<DeviceId, Map<String, Object>>();
            for (var device : router.devices()) {
                if (!device.attached()) continue;
                var row = row(device.id(), device.node() == NodeKind.REGISTRY ? "registry"
                        : device.wireless() ? "phone" : "computer");
                if (device.address() != null) row.put("lease", Map.of("address", device.address().toString()));
                row.put("online", device.running());
                out.put(device.id(), row);
            }
            for (var session : engine.lines().sessions(router.deviceId())) {
                if (!session.kind().equals("home")) continue;
                var row = row(session.customer(), "house");
                row.put("lease", Map.of("address", session.address().toString()));
                row.put("online", true);
                out.put(session.customer(), row);
            }
            out.forEach(this::facts);
            return out;
        });
    }

    private static Map<String, Object> row(DeviceId id, String kind) {
        var out = new LinkedHashMap<String, Object>();
        out.put("deviceId", id.toString());
        out.put("kind", kind);
        out.put("attached", true);
        return out;
    }

    private void facts(DeviceId id, Map<String, Object> row) {
        var router = engine.router(pos);
        var record = router.record(id);
        if (record != null) row.putAll(table(record));
        else {
            row.put("blocked", false);
            row.put("service", false);
        }
        row.put("state", router.status(id).word());
    }

    private static Map<String, Object> table(CustomerBook.Record record) {
        var out = new LinkedHashMap<String, Object>();
        out.put("deviceId", record.device().toString());
        if (!record.name().isEmpty()) out.put("name", record.name());
        out.put("blocked", record.blocked());
        out.put("service", record.service());
        if (record.service()) {
            out.put("down", record.down() == 0 ? (Object) false : record.down());
            out.put("up", record.up() == 0 ? (Object) false : record.up());
            out.put("bytes", record.bytes() < 0 ? (Object) false : record.bytes());
            out.put("ends", record.ends() == 0 ? (Object) false : record.ends());
        }
        out.put("used", Map.of("down", record.usedDown(), "up", record.usedUp()));
        return out;
    }

    private static Object[] fail(NetException error) {
        return new Object[] { null, error.code, error.getMessage() };
    }

    /** The router has an owner: its lists are for computers the owner has allowed. */
    private synchronized Object[] refused(IComputerAccess computer) {
        return allowed.contains(computer.getID()) ? null : new Object[] { null, "denied", "not allowed" };
    }

    @LuaFunction
    public final Object[] devices(IComputerAccess computer, IArguments args) throws LuaException {
        var refused = refused(computer);
        if (refused != null) return refused;
        Map<?, ?> options = args.optTable(0).orElse(Map.of());
        for (var key : options.keySet()) {
            if (!Set.of("only", "page").contains(key)) throw new LuaException("unknown field " + key);
        }
        int page = options.get("page") instanceof Number number ? number.intValue() : 1;
        var all = new ArrayList<>(rows().values());
        var out = new HashMap<String, Object>();
        out.put("devices", all.subList(Math.min(all.size(), (page - 1) * 64), Math.min(all.size(), page * 64)));
        out.put("page", page);
        out.put("pages", Math.max(1, (all.size() + 63) / 64));
        out.put("total", all.size());
        return new Object[] { out };
    }

    @LuaFunction
    public final Object[] device(IComputerAccess computer, String idOrAddress) {
        var refused = refused(computer);
        if (refused != null) return refused;
        var rows = rows();
        for (var entry : rows.entrySet()) {
            var lease = (Map<?, ?>) entry.getValue().get("lease");
            if (entry.getKey().toString().equals(idOrAddress)
                    || lease != null && lease.get("address").equals(idOrAddress)) {
                return new Object[] { entry.getValue() };
            }
        }
        return new Object[] { null, "not_found", "no device here has that address" };
    }

    @LuaFunction
    public final Object[] setDevice(IComputerAccess computer, IArguments args) throws LuaException {
        var deviceId = args.getString(0);
        var value = args.get(1);
        Map<?, ?> options = args.optTable(2).orElse(Map.of());
        synchronized (this) {
            if (!allowed.contains(computer.getID())) return new Object[] { null, "denied", "not allowed" };
        }
        try {
            var id = DeviceId.parse(deviceId);
            if (Boolean.FALSE.equals(value)) {
                return engine.router(pos).forget(id) ? new Object[] { Map.of("deviceId", deviceId) }
                        : new Object[] { null, "not_found", "the router keeps nothing about that device" };
            }
            var change = new CustomerBook.Change();
            for (var entry : ((Map<?, ?>) value).entrySet()) {
                var given = entry.getValue();
                switch ((String) entry.getKey()) {
                    case "name" -> change.name((String) given);
                    case "blocked" -> change.blocked((Boolean) given);
                    case "down" -> change.down(number(given, 0));
                    case "up" -> change.up(number(given, 0));
                    case "bytes" -> change.bytes(number(given, -1));
                    case "ends" -> change.ends(number(given, 0));
                    case "addBytes" -> change.addBytes(number(given, 0));
                    case "addSeconds" -> change.addSeconds(number(given, 0));
                    case "address" -> change.address(Ip4.parse((String) given));
                    case "service" -> {
                        if (!Boolean.FALSE.equals(given)) throw new NetException("invalid", "service = false only");
                        change.noService();
                    }
                    default -> throw new NetException("invalid", "unknown field " + entry.getKey());
                }
            }
            var request = (String) options.get("requestId");
            if (request == null && (change.addBytes != 0 || change.addSeconds != 0)) {
                throw new NetException("invalid", "addBytes and addSeconds need a requestId");
            }
            var result = engine.router(pos).change(id, change, new CustomerBook.Options(request, -1));
            return new Object[] { table(result.record()) };
        } catch (NetException e) {
            return fail(e);
        }
    }

    private static long number(Object value, long none) {
        if (Boolean.FALSE.equals(value)) return none;
        var number = (Double) value;
        if (number != Math.rint(number)) throw new NetException("invalid", "a whole number");
        return number.longValue();
    }
}
