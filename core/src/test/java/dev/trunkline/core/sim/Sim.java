package dev.trunkline.core.sim;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import dev.trunkline.core.addr.Ip4;
import dev.trunkline.core.engine.NetEngine;
import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.engine.NetLimits;
import dev.trunkline.core.graph.Medium;
import dev.trunkline.core.graph.NodeKind;
import dev.trunkline.core.graph.NodePos;
import dev.trunkline.core.graph.NodeSpec;
import dev.trunkline.core.host.HostStack;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;

/** A deterministic in-memory world: an engine, block placement helpers and an event log. */
final class Sim {
    record Event(int host, String name, List<Object> args) {
    }

    final List<Event> events = new ArrayList<>();
    NetEngine engine;
    long tick;

    Sim() {
        this(new NetLimits());
    }

    Sim(NetLimits limits) {
        engine = new NetEngine(limits, 1234, this::record);
        // Time stands still, so that the per-tick time budget never decides what a test sees.
        engine.setNanoClock(() -> 0);
    }

    void record(int host, String name, Object... args) {
        events.add(new Event(host, name, Arrays.asList(args)));
    }

    static NodePos at(int x, int y, int z) {
        return new NodePos("overworld", x, y, z);
    }

    void device(NodeKind kind, int x, int y, int z) {
        engine.put(NodeSpec.device(at(x, y, z), kind));
    }

    void device(NodeKind kind, int x, int y, int z, Map<String, String> attributes) {
        engine.put(NodeSpec.device(at(x, y, z), kind, attributes));
    }

    void cable(Medium medium, int fromX, int toX, int y, int z) {
        for (int x = fromX; x <= toX; x++) engine.put(NodeSpec.cable(at(x, y, z), medium));
    }

    HostStack computer(int id, int x, int y, int z) {
        device(NodeKind.NIC, x, y, z);
        engine.attachNic(id, "eth0", at(x, y, z));
        return engine.host(id);
    }

    void tick(int count) {
        for (int i = 0; i < count; i++) engine.tick(++tick);
    }

    int until(BooleanSupplier condition, int maxTicks) {
        for (int i = 0; i <= maxTicks; i++) {
            if (condition.getAsBoolean()) return i;
            tick(1);
        }
        return fail("condition not met within " + maxTicks + " ticks; last events " + tail());
    }

    private List<Event> tail() {
        return events.subList(Math.max(0, events.size() - 15), events.size());
    }

    static Ip4 address(HostStack host) {
        var info = host.interfaces().getFirst();
        return info.address() == null ? null : info.address().address();
    }

    void addressed(HostStack... hosts) {
        until(() -> Arrays.stream(hosts).allMatch(h -> address(h) != null), 400);
    }

    List<Event> events(int host, String name) {
        return events.stream().filter(e -> e.host == host && e.name.equals(name)).toList();
    }

    /** Pings and returns "ok" or the failure code. */
    String ping(HostStack from, Ip4 to, int ttl) {
        int id;
        try {
            id = from.ping(to, ttl);
        } catch (NetException e) {
            return e.code;
        }
        var found = new String[1];
        until(() -> events(from.id, "trunkline_ping").stream().anyMatch(e -> {
            if (!e.args.getFirst().equals(id)) return false;
            found[0] = (boolean) e.args.get(1) ? "ok" : (String) e.args.get(2);
            return true;
        }), 200);
        return found[0];
    }

    String ping(HostStack from, Ip4 to) {
        return ping(from, to, 32);
    }

    /** Router A (x=0) and router B (x=10) with a cable between them, one switch and computer on each side. */
    HostStack[] twoRouters() {
        device(NodeKind.ROUTER, 0, 0, 0);
        device(NodeKind.ROUTER, 10, 0, 0);
        cable(Medium.COPPER, 1, 9, 0, 0);
        device(NodeKind.SWITCH, -1, 0, 0);
        device(NodeKind.SWITCH, 11, 0, 0);
        var a = computer(1, -2, 0, 0);
        var b = computer(2, 12, 0, 0);
        addressed(a, b);
        return new HostStack[] { a, b };
    }

    /** One router with a switch and {@code count} computers on its east port. */
    List<HostStack> lan(int count) {
        device(NodeKind.ROUTER, 0, 0, 0);
        cable(Medium.FIBER, 1, count + 1, 0, 0);
        var out = new ArrayList<HostStack>();
        for (int i = 0; i < count; i++) out.add(computer(i + 1, i + 1, 0, 1));
        addressed(out.toArray(HostStack[]::new));
        return out;
    }

    static void expectCode(String code, Runnable action) {
        try {
            action.run();
            fail("expected " + code);
        } catch (NetException e) {
            assertTrue(e.code.equals(code), "expected " + code + " but got " + e.code);
        }
    }
}
