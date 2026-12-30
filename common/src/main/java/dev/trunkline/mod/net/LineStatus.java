package dev.trunkline.mod.net;

import dev.trunkline.core.addr.DeviceId;
import dev.trunkline.core.engine.NetEngine;
import dev.trunkline.core.graph.NodePos;
import dev.trunkline.mod.block.DeviceSettings;
import java.util.Locale;

/**
 * How a home router's connection to its provider is doing, for its screen and programs. {@code address},
 * {@code name} and {@code provider} are empty without one; {@code downRate} and {@code upRate} are bytes a second
 * (0 no limit), {@code remaining} bytes (-1 no limit), {@code until} wall milliseconds (0 never) and {@code used} the
 * bytes the provider has counted.
 */
public record LineStatus(State state, String line, String name, String address, long downRate, long upRate,
        long remaining, long until, long used, String provider) {
    public enum State {
        /** No internet side. */
        OFF,
        /** The internet side reaches no access router. */
        NO_PROVIDER,
        /** A provider is there and has not given an address yet. */
        WAITING,
        /** Up, with no paid service: only the provider's free destinations. */
        RESTRICTED,
        ACTIVE;

        public String word() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    private static LineStatus of(State state, String line) {
        return new LineStatus(state, line, "", "", 0, 0, -1, 0, 0, "");
    }

    public static LineStatus read(NetEngine engine, NodePos pos) {
        return engine.locked(() -> {
            var id = engine.deviceId(pos);
            if (id == null) return of(State.OFF, "");
            var wan = engine.router(pos).wan();
            var line = "r:" + id;
            if (wan.state().equals("none")) return of(State.OFF, line);
            var session = engine.lines().byLine(line);
            if (session == null) {
                if (wan.address() != null) {
                    return new LineStatus(State.ACTIVE, line, "", wan.address().toString(), 0, 0, -1, 0, 0, "");
                }
                return of(engine.providerAt(pos, wan.port()) ? State.WAITING : State.NO_PROVIDER, line);
            }
            var state = wan.state().equals("restricted") ? State.RESTRICTED : State.ACTIVE;
            var address = session.address().toString();
            var provider = provider(engine, session.access());
            var record = engine.book().record(session.access(), session.customer());
            if (record == null) return new LineStatus(state, line, "", address, 0, 0, -1, 0, 0, provider);
            return new LineStatus(state, line, record.name(), address, record.down(), record.up(), record.bytes(),
                    record.ends(), record.usedDown() + record.usedUp(), provider);
        });
    }

    /** The player who owns the access router of this line, or "". */
    public static String providerOwner(NetEngine engine, String line) {
        return engine.locked(() -> {
            var session = engine.lines().byLine(line);
            if (session == null) return "";
            for (var at : engine.routerPositions()) {
                if (session.access().equals(engine.deviceId(at))) {
                    return engine.node(at).attribute(DeviceSettings.OWNER);
                }
            }
            return "";
        });
    }

    /** What the provider calls itself: its registered name, else what its access router is called. */
    private static String provider(NetEngine engine, DeviceId access) {
        for (var at : engine.routerPositions()) {
            if (!access.equals(engine.deviceId(at))) continue;
            var node = engine.node(at);
            var asn = node.attribute(DeviceSettings.ASN);
            if (asn.matches("[0-9]{1,10}")) {
                var registered = engine.registry().providers().byAsn(Long.parseLong(asn));
                if (registered != null && registered.player().equals(node.attribute(DeviceSettings.OWNER))) {
                    return registered.name();
                }
            }
            return engine.router(at).name();
        }
        return "";
    }
}
