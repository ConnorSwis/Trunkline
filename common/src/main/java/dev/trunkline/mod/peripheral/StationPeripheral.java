package dev.trunkline.mod.peripheral;

import dan200.computercraft.api.lua.IArguments;
import dan200.computercraft.api.lua.LuaException;
import dan200.computercraft.api.lua.LuaFunction;
import dan200.computercraft.api.peripheral.IComputerAccess;
import dev.trunkline.core.engine.NetEngine;
import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.router.RouterState;
import dev.trunkline.mod.block.Accent;
import dev.trunkline.mod.block.DeviceBlockEntity;
import dev.trunkline.mod.block.DeviceType;
import dev.trunkline.mod.device.DeviceNames;
import dev.trunkline.mod.net.NetworkService;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * What the devices which are not routers share: their facts in {@code info()}, their settings in {@code set()} and the
 * calls every machine has. Each device adds its own facts and settings.
 */
public abstract class StationPeripheral extends DevicePeripheral {
    protected StationPeripheral(DeviceBlockEntity entity) {
        super(entity);
    }

    // ---- facts ----

    /**
     * The device's own facts, after the common ones. Each adds only what this computer may see; {@link #status} has
     * been asked before, and what it says is already redacted.
     */
    protected void facts(NetworkService service, NetEngine engine, IComputerAccess computer, Map<String, Object> out) {
    }

    private boolean mayReadName(NetEngine engine, IComputerAccess computer) {
        try {
            requireNameRead(engine, computer);
            return true;
        } catch (NetException e) {
            return false;
        }
    }

    /** Whether the block has a password page: a rack has none, and a locker keeps its own. */
    private boolean passwordPage() {
        var type = entity().type();
        return type != DeviceType.RACK && type != DeviceType.LOCKER;
    }

    /** Everything about the device which this computer may see, in one table. */
    @LuaFunction(mainThread = true)
    public final Object[] info(IComputerAccess computer) throws LuaException {
        return reply((service, engine) -> {
            var out = new LinkedHashMap<String, Object>();
            out.put("type", getType());
            out.put("deviceId", deviceId(service, engine));
            out.put("unlocked", engine.isUnlocked(computer.getID(), pos));
            status(service, engine, out);
            if (!mayRead(engine, computer)) redact(out);
            if (mayRead(engine, computer)) out.put("counters", counters(service, engine));
            var accent = entity().accent();
            if (accent >= 0) out.put("accent", accent);
            if (mayReadName(engine, computer)) {
                out.put("name", DeviceNames.of(entity()));
                if (passwordPage()) out.putAll(controlFacts(service, engine));
            }
            facts(service, engine, computer, out);
            return one(out);
        });
    }

    // ---- settings ----

    /** The names of the device's own settings, besides name, accent, password and ownerOnly. */
    protected Set<String> keys() {
        return Set.of();
    }

    /** A change to be made, once everything about it has been checked. */
    protected interface Setting {
        /** Checks who asks and what for; what it returns makes the change and cannot be refused. */
        Runnable check(NetworkService service, NetEngine engine, IComputerAccess computer);
    }

    /** The device's own settings of {@code table}; a wrong type raises here. */
    protected Setting settings(Map<?, ?> table) throws LuaException {
        return (service, engine, computer) -> () -> {
        };
    }

    /** The settings of the password and who may remove the block. */
    protected Set<String> controlKeys() {
        return passwordPage() || entity().type() == DeviceType.RACK ? Set.of("password", "ownerOnly") : Set.of();
    }

    /** Checks a change of the password or protection and returns it. */
    protected Runnable control(NetworkService service, NetEngine engine, IComputerAccess computer, String password,
            Boolean keep) {
        checkControl(engine, computer, password, keep);
        return () -> applyControl(service, engine, computer, password, keep);
    }

    /** {@code set(changes)}: the settings by the names {@code info} gives them; all of them or none. */
    @LuaFunction(mainThread = true)
    public final Object[] set(IComputerAccess computer, IArguments args) throws LuaException {
        Map<?, ?> table = args.getTable(0);
        var allowed = new HashSet<>(Set.of("name", "accent"));
        allowed.addAll(controlKeys());
        allowed.addAll(keys());
        for (var key : table.keySet()) {
            if (!(key instanceof String field && allowed.contains(field))) throw new LuaException("unknown field " + key);
        }
        var name = table.containsKey("name") ? string(table, "name") : null;
        var password = table.containsKey("password") ? string(table, "password") : null;
        var keep = table.containsKey("ownerOnly") ? bool(table, "ownerOnly") : null;
        var accent = table.get("accent");
        int rgb = Accent.NONE;
        if (accent instanceof Double d && d == Math.rint(d) && d >= 0 && d <= 0xFFFFFF) rgb = d.intValue();
        else if (accent != null && !Boolean.FALSE.equals(accent)) {
            throw new LuaException("a colour is 0x000000 to 0xFFFFFF, or false for none");
        }
        var own = settings(table);
        int colour = rgb;
        return reply((service, engine) -> {
            if (name != null) requireRename(engine, computer);
            if (accent != null || table.isEmpty()) requireUnlocked(engine, computer);
            var checkedName = name == null ? null : RouterState.checkName(name);
            var controls = password != null || keep != null
                    ? control(service, engine, computer, password, keep) : null;
            var device = own.check(service, engine, computer);
            if (entity().isRemoved()) throw new NetException("not_found", "the block is gone");
            budget(engine, computer);
            device.run();
            if (checkedName != null) DeviceNames.set(entity(), checkedName);
            if (accent != null) entity().setAccent(colour);
            if (controls != null) controls.run();
            return one(true);
        });
    }

    protected static String string(Map<?, ?> table, String key) throws LuaException {
        if (table.get(key) instanceof String s) return s;
        throw new LuaException("bad field " + key + " (string expected)");
    }

    protected static boolean bool(Map<?, ?> table, String key) throws LuaException {
        if (table.get(key) instanceof Boolean b) return b;
        throw new LuaException("bad field " + key + " (boolean expected)");
    }

    // ---- why something does not work ----

    /** {@code diagnose()}: checks of the device. */
    @LuaFunction(mainThread = true)
    public final Object[] diagnose(IComputerAccess computer) throws LuaException {
        return reply((service, engine) -> {
            requireLook(engine, computer);
            var out = new ArrayList<Map<String, Object>>();
            for (var check : checks(service, engine)) {
                out.add(Map.of("check", check.name(), "ok", check.ok(), "detail", String.valueOf(check.detail())));
            }
            return one(out);
        });
    }

    // ---- computer rights ----

    /** The rights of this computer, and whatever else {@code access()} tells. Only some devices give rights. */
    protected Map<String, Object> accessTable(NetworkService service, NetEngine engine, IComputerAccess computer) {
        var out = new LinkedHashMap<String, Object>();
        out.put("rights", List.of());
        out.put("requested", List.of());
        return out;
    }

    private static NetException noRights() {
        return new NetException("invalid", "this device gives no computer rights; call unlock(password)");
    }

    /** Takes the rights of another computer away. */
    protected void removeComputer(NetworkService service, NetEngine engine, IComputerAccess computer, int other) {
        throw noRights();
    }

    /** Why rights cannot be asked for here. */
    protected NetException requestRefusal() {
        return noRights();
    }

    /** {@code {rights, requested, computers?}}: what this computer may do; giving rights is done at the screen. */
    @LuaFunction(mainThread = true)
    public final Object[] access(IComputerAccess computer) throws LuaException {
        return reply((service, engine) -> one(accessTable(service, engine, computer)));
    }

    @LuaFunction(mainThread = true)
    public final Object[] requestAccess(IComputerAccess computer, IArguments args) throws LuaException {
        args.getString(0);
        args.getTable(1);
        return reply((service, engine) -> {
            throw requestRefusal();
        });
    }

    @LuaFunction(mainThread = true)
    public final Object[] removeAccess(IComputerAccess computer, int other) throws LuaException {
        return reply((service, engine) -> {
            removeComputer(service, engine, computer, other);
            return one(true);
        });
    }
}
