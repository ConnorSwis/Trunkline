package dev.trunkline.mod.peripheral;

import dan200.computercraft.api.lua.LuaException;
import dan200.computercraft.api.peripheral.IComputerAccess;
import dev.trunkline.core.addr.DeviceId;
import dev.trunkline.core.engine.NetEngine;
import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.graph.Face;
import dev.trunkline.core.addr.Cidr;
import dev.trunkline.core.firewall.Rule;
import dev.trunkline.core.security.ComputerRights;
import dev.trunkline.mod.block.DeviceBlockEntity;
import dev.trunkline.mod.net.NetworkService;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * What the calls of a router share: who may do what (the device password, the rights the owner gave a computer and the
 * home password of a managed router), the sides and the reading of arguments.
 */
abstract class RouterBase extends DevicePeripheral {
    RouterBase(DeviceBlockEntity entity) {
        super(entity);
    }

    /** A computer the owner has given rights: its rights count, with or without the password. */
    @Override
    protected void requireUnlocked(NetEngine engine, IComputerAccess computer) {
        if (!mayManage(engine, computer)) {
            if (rights(engine, computer).isEmpty()) super.requireUnlocked(engine, computer);
            throw denied(ComputerRights.SETTINGS);
        }
    }

    /** Whether the computer may change the settings: by its right, or without any by the password. */
    boolean mayManage(NetEngine engine, IComputerAccess computer) {
        var rights = rights(engine, computer);
        return rights.isEmpty() ? engine.isUnlocked(computer.getID(), pos) : rights.contains(ComputerRights.SETTINGS);
    }

    /** Whether the computer may set and see service: by the right "lines" or the device password. */
    boolean mayServe(NetEngine engine, IComputerAccess computer) {
        return rights(engine, computer).contains(ComputerRights.LINES) || engine.isUnlocked(computer.getID(), pos);
    }

    void requireService(NetEngine engine, IComputerAccess computer) {
        if (!mayServe(engine, computer)) throw denied(ComputerRights.LINES);
    }

    // What the home password of a managed router gives: the home side. Everything which does not ask for one of
    // the two methods below needs management.

    /** Whether the computer has the home password only. */
    boolean homeOnly(NetEngine engine, IComputerAccess computer) {
        return engine.isHomeUnlocked(computer.getID(), pos) && !mayRead(engine, computer);
    }

    boolean mayHomeRead(NetEngine engine, IComputerAccess computer) {
        return engine.isHomeUnlocked(computer.getID(), pos) || mayRead(engine, computer);
    }

    void requireHomeRead(NetEngine engine, IComputerAccess computer) {
        if (!engine.isHomeUnlocked(computer.getID(), pos)) requireRead(engine, computer);
    }

    void requireHome(NetEngine engine, IComputerAccess computer) {
        if (!engine.isHomeUnlocked(computer.getID(), pos)) requireUnlocked(engine, computer);
    }

    /** The provider side of a home router, or -1. */
    int wanPort(NetEngine engine) {
        return engine.router(pos).wan().port();
    }

    /** A managed router with no device password is still closed to whoever it is managed for. */
    @Override
    protected boolean mayLook(NetEngine engine, IComputerAccess computer) {
        if (!rights(engine, computer).isEmpty()) return true;
        return engine.managed(pos) ? engine.isUnlocked(computer.getID(), pos) : super.mayLook(engine, computer);
    }

    boolean mayHomeLook(NetEngine engine, IComputerAccess computer) {
        return engine.isHomeUnlocked(computer.getID(), pos) || mayLook(engine, computer);
    }

    void requireHomeLook(NetEngine engine, IComputerAccess computer) {
        if (!engine.isHomeUnlocked(computer.getID(), pos)) requireLook(engine, computer);
    }

    @Override
    protected void requireRead(NetEngine engine, IComputerAccess computer) {
        if (mayRead(engine, computer)) return;
        throw new NetException("denied", "this router does not show that to this computer; call requestAccess and"
                + " have the owner allow it on the router's screen, or call unlock(password)");
    }

    /** A computer with any right on this router may read, with or without the password. */
    @Override
    protected boolean mayRead(NetEngine engine, IComputerAccess computer) {
        if (!rights(engine, computer).isEmpty()) return true;
        return engine.managed(pos) ? engine.isUnlocked(computer.getID(), pos) : super.mayRead(engine, computer);
    }

    /** For what only a right the owner has given allows. The password alone does not do. */
    void requireRight(NetEngine engine, IComputerAccess computer, String right) {
        if (!rights(engine, computer).contains(right)) throw denied(right);
    }

    static NetException denied(String right) {
        return new NetException("denied", "the owner has not given this computer the right \"" + right
                + "\"; call requestAccess or unlock(password)");
    }

    DeviceId router(NetEngine engine) {
        var id = engine.deviceId(pos);
        if (id == null) throw new NetException("not_found", "the device is not part of the network");
        return id;
    }

    /**
     * The answer to a change with a request id, given only once it is on disk; else a failure, and the same request
     * may be sent again. Server thread.
     */
    Object[] onDisk(NetworkService service, String requestId, boolean repeated, Object answer) {
        if (!repeated) service.requestApplied(pos, requestId);
        if (!service.keepGrant(!repeated)) {
            return new Object[] { null, "storage_full",
                    "it is on but could not be saved yet; ask again with the same requestId" };
        }
        return one(answer);
    }

    /** The budget of a change: its own one for a change with a request id. */
    void spend(NetworkService service, NetEngine engine, IComputerAccess computer, String requestId) {
        if (requestId == null) {
            budget(engine, computer);
        } else {
            service.requireRequestRoom(pos, requestId);
            DeviceWatch.changedBy(pos, computer.getID());
        }
    }

    static String side(int port) {
        return Face.values()[port].name().toLowerCase(Locale.ROOT);
    }

    static int port(String side) {
        var name = switch (side) {
            case "top" -> "up";
            case "bottom" -> "down";
            default -> side;
        };
        for (var face : Face.values()) {
            if (side(face.ordinal()).equals(name)) return face.ordinal();
        }
        throw new NetException("invalid", "no such side; use down, up, north, south, west or east");
    }

    static String word(Enum<?> value) {
        return value.name().toLowerCase(Locale.ROOT);
    }

    static Rule rule(Map<?, ?> table) throws LuaException {
        fields(table, Set.of("action", "proto", "from", "to", "port"));
        var action = text(table, "action");
        if (!action.equals("allow") && !action.equals("deny")) throw new NetException("invalid", "action is allow or deny");
        int low = 0, high = 0;
        var port = table.get("port");
        if (port instanceof Map<?, ?> range) {
            var bounds = list(range, "port");
            if (bounds.size() != 2) throw new NetException("invalid", "port is n or {low, high}");
            low = whole(bounds.get(0));
            high = whole(bounds.get(1));
        } else if (port != null) {
            low = high = whole(port);
        }
        if (port != null && low == 0) throw new NetException("invalid", "invalid port range");
        return new Rule(action.equals("allow"), table.get("proto") == null ? null : text(table, "proto"),
                table.get("from") == null ? null : Cidr.parse(text(table, "from")),
                table.get("to") == null ? null : Cidr.parse(text(table, "to")), low, high);
    }

    // ---- argument checks ----

    static void fields(Map<?, ?> table, Set<String> allowed) throws LuaException {
        for (var key : table.keySet()) {
            if (!(key instanceof String name && allowed.contains(name))) throw new LuaException("unknown field " + key);
        }
    }

    static String text(Map<?, ?> table, String key) throws LuaException {
        if (table.get(key) instanceof String s) return s;
        throw new LuaException("bad field " + key + " (string expected)");
    }

    static boolean bool(Map<?, ?> table, String key, boolean fallback) {
        var value = table.get(key);
        if (value == null) return fallback;
        if (value instanceof Boolean b) return b;
        throw new NetException("invalid", key + " must be true or false");
    }

    /** A whole number, not negative. */
    static long amount(Map<?, ?> table, String key, long fallback) {
        var value = table.get(key);
        if (value == null) return fallback;
        if (value instanceof Double d && d == Math.rint(d) && d >= 0 && d <= 1e15) return d.longValue();
        throw new NetException("invalid", key + " is a whole number");
    }

    /** A limit: a whole number, or false for none, which is {@code none}. */
    static long limit(Map<?, ?> table, String key, long none) {
        return Boolean.FALSE.equals(table.get(key)) ? none : amount(table, key, none);
    }

    static Map<?, ?> table(Object value, String name) throws LuaException {
        if (value instanceof Map<?, ?> map) return map;
        throw new LuaException("bad field " + name + " (table expected)");
    }

    static List<Object> list(Map<?, ?> table, String name) throws LuaException {
        var out = new ArrayList<>(table.size());
        for (int i = 1; i <= table.size(); i++) {
            var value = table.get((double) i);
            if (value == null) throw new LuaException(name + " must be a list");
            out.add(value);
        }
        return out;
    }

    static List<String> strings(Object value, String name) throws LuaException {
        var out = new ArrayList<String>();
        for (var element : list(table(value, name), name)) {
            if (!(element instanceof String s)) throw new LuaException(name + " must be a list of strings");
            out.add(s);
        }
        return out;
    }

    static int whole(Object value) {
        if (value instanceof Double d && d == Math.rint(d) && d >= 0 && d <= 65535) return d.intValue();
        throw new NetException("invalid", "ports are whole numbers 1..65535");
    }
}
