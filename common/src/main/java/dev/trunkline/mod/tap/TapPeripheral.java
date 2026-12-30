package dev.trunkline.mod.tap;

import dan200.computercraft.api.lua.IArguments;
import dan200.computercraft.api.lua.LuaException;
import dan200.computercraft.api.lua.LuaFunction;
import dan200.computercraft.api.peripheral.IComputerAccess;
import dev.trunkline.core.engine.NetEngine;
import dev.trunkline.core.engine.NetException;
import dev.trunkline.mod.net.NetworkService;
import dev.trunkline.mod.peripheral.StationPeripheral;
import java.nio.ByteBuffer;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * {@code trunkline_tap}: a program's side of a cable tap. Starting and stopping need {@code unlock}; reading what
 * was copied needs it once the tap has a password.
 */
public final class TapPeripheral extends StationPeripheral {
    private final CableTapBlockEntity tap;
    private final Set<IComputerAccess> computers = ConcurrentHashMap.newKeySet();

    TapPeripheral(CableTapBlockEntity tap) {
        super(tap);
        this.tap = tap;
    }

    @Override
    public void attach(IComputerAccess computer) {
        super.attach(computer);
        computers.add(computer);
    }

    @Override
    public void detach(IComputerAccess computer) {
        super.detach(computer);
        computers.remove(computer);
    }

    /** There is something to read again. From any thread. */
    void queued() {
        for (var computer : computers) {
            if (mayHear(computer)) computer.queueEvent("trunkline_tap", computer.getAttachmentName());
        }
    }

    private void allowed(NetEngine engine, IComputerAccess computer, boolean change) {
        if (change && !engine.hasDevicePassword(pos)) {
            throw new NetException("denied", "a program can start or stop this tap only once it has a password: "
                    + "set one with /trunkline password set <x> <y> <z> <password> or on the tap's screen, then "
                    + "call unlock(password)");
        }
        if (change) requireUnlocked(engine, computer);
        else requireRead(engine, computer);
        if (tap.isRemoved()) throw new NetException("not_found", "the tap is gone");
    }

    /** {@code start(filter?)} with {@code {proto=, host=, port=}}. */
    @LuaFunction(mainThread = true)
    public final Object[] start(IComputerAccess computer, IArguments args) throws LuaException {
        Map<?, ?> wanted = args.optTable(0).orElse(Map.of());
        return reply((service, engine) -> {
            allowed(engine, computer, true);
            var port = wanted.get("port");
            if (port != null && !(port instanceof Number)) throw new NetException("invalid", "a port is a number");
            tap.start(new CableTapBlockEntity.Filter(text(wanted.get("proto")), text(wanted.get("host")),
                    port == null ? 0 : ((Number) port).intValue()));
            return one(true);
        });
    }

    private static String text(Object value) {
        if (value != null && !(value instanceof String)) throw new NetException("invalid", "a filter is text");
        return (String) value;
    }

    @LuaFunction(mainThread = true)
    public final Object[] stop(IComputerAccess computer) throws LuaException {
        return reply((service, engine) -> {
            allowed(engine, computer, true);
            tap.stop();
            return one(true);
        });
    }

    /** The oldest copied packet, or nil. */
    @LuaFunction(mainThread = true)
    public final Object[] read(IComputerAccess computer) throws LuaException {
        return reply((service, engine) -> {
            allowed(engine, computer, false);
            var packet = tap.read();
            if (packet == null) return one(null);
            var out = new LinkedHashMap<String, Object>();
            out.put("time", packet.time());
            out.put("proto", packet.proto());
            out.put("src", packet.src());
            out.put("dst", packet.dst());
            out.put("srcPort", packet.srcPort());
            out.put("dstPort", packet.dstPort());
            out.put("size", packet.size());
            out.put("data", ByteBuffer.wrap(packet.data()));
            return one(out);
        });
    }

    /** With the right to read: {@code running, queued, seen, copied, dropped, enabled, filter}. */
    @Override
    protected void facts(NetworkService service, NetEngine engine, IComputerAccess computer, Map<String, Object> out) {
        if (!mayRead(engine, computer) || tap.isRemoved()) return;
        var stats = tap.stats();
        out.put("seen", stats.seen());
        out.put("copied", stats.copied());
        out.put("dropped", stats.dropped());
        out.put("running", stats.running());
        out.put("queued", stats.queued());
        out.put("enabled", CableTapBlockEntity.enabled());
        var filter = tap.filter();
        var wanted = new LinkedHashMap<String, Object>();
        if (!filter.proto().isEmpty()) wanted.put("proto", filter.proto());
        if (!filter.host().isEmpty()) wanted.put("host", filter.host());
        if (filter.port() != 0) wanted.put("port", filter.port());
        out.put("filter", wanted);
    }
}
