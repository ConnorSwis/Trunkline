package dev.trunkline.mod.peripheral;

import dan200.computercraft.api.lua.IArguments;
import dan200.computercraft.api.lua.LuaException;
import dan200.computercraft.api.lua.LuaFunction;
import dan200.computercraft.api.peripheral.IComputerAccess;
import dan200.computercraft.api.peripheral.IPeripheral;
import dev.trunkline.core.LuaValues;
import dev.trunkline.core.addr.DeviceId;
import dev.trunkline.core.engine.Check;
import dev.trunkline.core.engine.NetEngine;
import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.graph.NodePos;
import dev.trunkline.core.security.ComputerRights;
import dev.trunkline.mod.block.DeviceSettings;
import dev.trunkline.mod.gui.Permissions;
import dev.trunkline.mod.net.Managed;
import dev.trunkline.mod.block.Accent;
import dev.trunkline.mod.block.DeviceBlockEntity;
import dev.trunkline.mod.block.DeviceType;
import dev.trunkline.mod.device.DeviceNames;
import dev.trunkline.mod.device.DeviceVault;
import dev.trunkline.mod.net.NetworkService;
import dev.trunkline.mod.net.Positions;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import net.minecraft.server.level.ServerLevel;

/**
 * What every device peripheral offers. Methods run on computer threads,
 * so they only talk to the network engine and never look at the world. Failures are
 * {@code nil, code, message}.
 */
public abstract class DevicePeripheral implements IPeripheral {
    private final DeviceBlockEntity entity;
    private final String type;
    /** Captured on the server thread when the peripheral is created. */
    protected final NodePos pos;
    final DeviceEvents events = new DeviceEvents();
    final DeviceWatch.State watched = new DeviceWatch.State();

    protected DevicePeripheral(DeviceBlockEntity entity) {
        this.entity = entity;
        this.type = entity.type().peripheralType();
        this.pos = Positions.node(entity.getLevel(), entity.getBlockPos());
    }

    @Override
    public String getType() {
        return type;
    }

    @Override
    public Object getTarget() {
        return entity;
    }

    @Override
    public boolean equals(IPeripheral other) {
        return other == this || other instanceof DevicePeripheral device && device.entity == entity;
    }

    @Override
    public void attach(IComputerAccess computer) {
        events.attach(computer, this::listen);
        DeviceWatch.watch(this);
    }

    @Override
    public void detach(IComputerAccess computer) {
        events.detach(computer);
        if (events.isEmpty()) DeviceWatch.unwatch(this);
    }

    /** What else a computer of this device listens for. Called under the engine lock. */
    List<AutoCloseable> listen(NetEngine engine) {
        return List.of();
    }

    protected interface Body {
        Object[] run(NetworkService service, NetEngine engine) throws LuaException;
    }

    protected static Object[] reply(Body body) throws LuaException {
        var service = NetworkService.current();
        if (service == null || service.engine() == null) {
            return new Object[] { null, "unreachable", "the network is not available" };
        }
        try {
            return LuaValues.freshAll(body.run(service, service.engine()));
        } catch (NetException e) {
            return new Object[] { null, e.code, e.getMessage() };
        } catch (IllegalArgumentException e) {
            return new Object[] { null, "invalid", e.getMessage() == null ? "invalid value" : e.getMessage() };
        }
    }

    protected static Object[] one(Object value) {
        return new Object[] { value };
    }

    /** Refuses a change unless this computer has unlocked the device. */
    protected void requireUnlocked(NetEngine engine, IComputerAccess computer) {
        if (!engine.isUnlocked(computer.getID(), pos)) throw locked(engine);
    }

    private NetException locked(NetEngine engine) {
        return new NetException("denied", engine.hasDevicePassword(pos)
                ? "the device is locked; call unlock(password) first"
                : "the device has no password yet; set one on its screen, then call unlock(password)");
    }

    /** The rights the owner has given this computer here; only routers give any. */
    protected Set<String> rights(NetEngine engine, IComputerAccess computer) {
        return engine.locked(() -> {
            var id = engine.deviceId(pos);
            return id == null ? Set.<String>of() : engine.rights().of(id, computer.getID());
        });
    }

    /** Changes a program may make at once, and then a second. */
    private static final double BURST = 40, PER_TICK = 10.0 / 20;
    private static final Map<DeviceBlockEntity, double[]> BUDGETS = Collections.synchronizedMap(new WeakHashMap<>());

    /**
     * Call in every setter once the computer is allowed and before anything changes: fails with
     * {@code rate_limited} over the budget, and records who changes the device.
     */
    protected void budget(NetEngine engine, IComputerAccess computer) {
        long now = engine.now();
        var bucket = BUDGETS.computeIfAbsent(entity, k -> new double[] { BURST, now });
        synchronized (bucket) {
            double left = Math.min(BURST, bucket[0] + Math.max(0, now - bucket[1]) * PER_TICK);
            bucket[1] = now;
            bucket[0] = left < 1 ? left : left - 1;
            if (left < 1) throw new NetException("rate_limited", "too many changes of this device; wait a second");
        }
        DeviceWatch.changedBy(pos, computer.getID());
    }

    /**
     * What a stranger's screen shows ({@code info}, {@code diagnose}, {@code ports}) is open to any computer until the
     * device has a password; then it needs {@code unlock} too.
     */
    protected boolean mayLook(NetEngine engine, IComputerAccess computer) {
        return !engine.hasDevicePassword(pos) || engine.isUnlocked(computer.getID(), pos);
    }

    /**
     * The lists and settings, which a stranger's screen does not show: open only on a device which has neither an
     * owner nor a password. Else they need the password, or on a router a right.
     */
    protected boolean mayRead(NetEngine engine, IComputerAccess computer) {
        if (engine.isUnlocked(computer.getID(), pos)) return true;
        if (engine.hasDevicePassword(pos)) return false;
        var node = engine.node(pos);
        return node == null || node.attribute(DeviceSettings.OWNER).isEmpty();
    }

    /** Whether that is a network card of the computer which asks: what is written about itself is open to it. */
    protected static boolean itself(NetEngine engine, IComputerAccess computer, DeviceId id) {
        return engine.host(computer.getID()).interfaces().stream().anyMatch(i -> id.equals(i.deviceId()));
    }

    protected void requireLook(NetEngine engine, IComputerAccess computer) {
        if (!mayLook(engine, computer)) throw locked(engine);
    }

    /** Whether an event which tells what the device sees may go to this computer. From any thread. */
    protected boolean mayHear(IComputerAccess computer) {
        var service = NetworkService.current();
        return service != null && service.engine() != null && mayRead(service.engine(), computer);
    }

    protected void requireRead(NetEngine engine, IComputerAccess computer) {
        if (!mayRead(engine, computer)) throw locked(engine);
    }

    /** Takes out of {@code info} what a computer which may not read must not see. */
    protected void redact(Map<String, Object> out) {
    }

    /** Who may {@code factoryReset()}: whoever may change the settings. */
    protected void requireReset(NetEngine engine, IComputerAccess computer) {
        requireUnlocked(engine, computer);
    }

    /**
     * Back to a blank device, in place; the owner and things in slots stay. An operator can bring the settings back
     * for a while.
     */
    @LuaFunction(mainThread = true)
    public final Object[] factoryReset(IComputerAccess computer) throws LuaException {
        return reply((service, engine) -> {
            if (entity.type() == DeviceType.RACK) throw new NetException("invalid", "a server rack has no settings");
            requireReset(engine, computer);
            if (engine.removalProtected(pos)) {
                throw new NetException("denied", "only the owner can remove this device, so only the owner can reset it,"
                        + " on its screen");
            }
            if (entity.isRemoved() || !(entity.getLevel() instanceof ServerLevel level)
                    || !DeviceVault.get(level.getServer()).clear(level, entity.getBlockPos(), null)) {
                throw new NetException("not_found", "the block is gone");
            }
            return one(true);
        });
    }

    /** The persistent id, or a failure if the block is not part of the network. */
    protected String deviceId(NetworkService service, NetEngine engine) {
        var id = engine.deviceId(pos);
        if (id == null) throw new NetException("not_found", "the device is not part of the network");
        return id.toString();
    }

    protected void status(NetworkService service, NetEngine engine, Map<String, Object> out) {
        out.put("linked", engine.diagnoseDevice(pos).stream()
                .anyMatch(c -> (c.name().equals("link") || c.name().startsWith("port ")) && c.ok()));
    }

    /** Frames through the device since the server started. */
    protected Map<String, Object> counters(NetworkService service, NetEngine engine) {
        var sum = engine.deviceCounters(pos);
        return traffic(sum.rxPackets(), sum.txPackets(), sum.rxBytes(), sum.txBytes(), sum.drops());
    }

    protected List<Check> checks(NetworkService service, NetEngine engine) {
        return engine.diagnoseDevice(pos);
    }

    /** The entity, for the calls which work on the block itself. */
    protected final DeviceBlockEntity entity() {
        return entity;
    }

    /** Refused if this computer may not read the device's name: it has a password which was not given. */
    protected void requireNameRead(NetEngine engine, IComputerAccess computer) {
        requireLook(engine, computer);
    }

    /** Who may rename the device: whoever may change its settings. */
    protected void requireRename(NetEngine engine, IComputerAccess computer) {
        requireUnlocked(engine, computer);
    }

    /** Fails for a block without a password page: a rack has none, and a locker keeps its own. */
    private void requirePasswordPage() {
        if (entity.type() == DeviceType.RACK || entity.type() == DeviceType.LOCKER) {
            throw new NetException("invalid", "this block has no password page a program can read or change");
        }
    }

    /** More facts about who controls the device. */
    void control(NetEngine engine, Map<String, Object> out) {
    }

    /** {@code {password, ownerOnly, owner?}}: whether there is a password, and who may remove the block. */
    protected Map<String, Object> controlFacts(NetworkService service, NetEngine engine) {
        requirePasswordPage();
        var out = new LinkedHashMap<String, Object>();
        out.put("password", engine.hasDevicePassword(pos));
        out.put("ownerOnly", engine.removalProtected(pos));
        var owner = Permissions.owner(service, pos);
        var cache = service.server().getProfileCache();
        if (owner != null && cache != null) cache.get(owner).ifPresent(p -> out.put("owner", p.getName()));
        control(engine, out);
        return out;
    }

    /** Throws unless the device's password and protection could be changed this way. */
    protected void checkControl(NetEngine engine, IComputerAccess computer, String password, Boolean keep) {
        requireUnlocked(engine, computer);
        requirePasswordPage();
        if (Boolean.FALSE.equals(keep) && engine.removalProtected(pos)) {
            if (!rights(engine, computer).contains(ComputerRights.SETTINGS)) {
                throw new NetException("denied", "only the owner, or a computer to which the owner has given the"
                        + " right \"settings\", may turn this off");
            }
            if (engine.managed(pos)) {
                throw new NetException("conflict", "a managed router stays protected; switch managing off first");
            }
        }
        if (password != null && password.getBytes(StandardCharsets.UTF_8).length > 128) {
            throw new NetException("invalid", "a password is at most 128 bytes");
        }
        if (entity.isRemoved()) throw new NetException("not_found", "the block is gone");
    }

    /** After {@link #checkControl}; server thread. */
    protected void applyControl(NetworkService service, NetEngine engine, IComputerAccess computer, String password,
            Boolean keep) {
        if (password != null) {
            Managed.setDevicePassword(service, pos, password);
            if (!password.isEmpty()) engine.keepUnlocked(computer.getID(), pos);
        }
        if (keep != null) {
            service.changeSettings(pos, Collections.singletonMap(DeviceSettings.KEEP, keep ? "true" : null));
        }
    }

    /** Who may see the traffic counters: any computer, but for a managed router. */
    protected void requireCounters(NetEngine engine, IComputerAccess computer) {
    }

    /** The checks of {@code diagnose()}. */
    protected List<Map<String, Object>> diagnosis(NetworkService service, NetEngine engine) {
        var out = new ArrayList<Map<String, Object>>();
        for (var check : checks(service, engine)) {
            out.add(Map.of("check", check.name(), "ok", check.ok(), "detail", String.valueOf(check.detail())));
        }
        return out;
    }

    @LuaFunction
    public final Object[] unlock(IComputerAccess computer, IArguments args) throws LuaException {
        ByteBuffer buffer = args.getBytes(0);
        var password = new byte[buffer.remaining()];
        buffer.duplicate().get(password);
        return reply((service, engine) -> {
            if (engine.unlockDevice(computer.getID(), pos, password)) return one(true);
            return new Object[] { null, "denied", "wrong password, or the owner has not set one" };
        });
    }

    protected static Map<String, Object> traffic(long rxPackets, long txPackets, long rxBytes, long txBytes, long drops) {
        var out = new LinkedHashMap<String, Object>();
        out.put("rxPackets", rxPackets);
        out.put("txPackets", txPackets);
        out.put("rxBytes", rxBytes);
        out.put("txBytes", txBytes);
        out.put("drops", drops);
        return out;
    }
}
