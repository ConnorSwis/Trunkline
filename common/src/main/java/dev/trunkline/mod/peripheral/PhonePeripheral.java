package dev.trunkline.mod.peripheral;

import dan200.computercraft.api.lua.LuaException;
import dan200.computercraft.api.lua.LuaFunction;
import dan200.computercraft.api.peripheral.IComputerAccess;
import dev.trunkline.core.engine.NetEngine;
import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.phone.PhoneConfig;
import dev.trunkline.core.phone.PhoneStatus;
import dev.trunkline.mod.block.DeviceBlockEntity;
import dev.trunkline.mod.gui.phone.PhoneScreens;
import dev.trunkline.mod.net.NetworkService;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * A phone block. A program can place and end calls, but nothing here answers one or opens a microphone: that
 * takes a player at the phone.
 */
final class PhonePeripheral extends StationPeripheral {
    private static final Set<String> FIELDS = Set.of("number", "domain", "exchange", "account", "password");

    private final ProgramAccess budget = new ProgramAccess();

    PhonePeripheral(DeviceBlockEntity entity) {
        super(entity);
    }

    private static Map<String, Object> state(NetEngine engine, int host) {
        PhoneStatus status = engine.phones().status(host);
        var out = new LinkedHashMap<String, Object>();
        out.put("state", status.state().code());
        if (status.callId() != null) out.put("call", status.callId());
        if (status.peer() != null) out.put("peer", status.peer());
        if (status.callId() != null) out.put("verified", status.verified());
        if (status.peerAddress() != null) out.put("peerAddress", status.peerAddress().toString());
        if (status.direction() != null) out.put("direction", status.direction());
        out.put("registered", status.registered());
        out.put("muted", status.muted());
        out.put("awaitingConsent", status.awaitingConsent());
        out.put("voice", engine.phones().voiceStatusOf(host));
        if (status.reason() != null) out.put("reason", status.reason());
        var config = engine.phones().config(host);
        if (config != null) out.put("number", config.number());
        return out;
    }

    @Override
    protected void status(NetworkService service, NetEngine engine, Map<String, Object> out) {
        super.status(service, engine, out);
        out.putAll(state(engine, engine.phones().hostId(pos)));
    }

    @Override
    protected void redact(Map<String, Object> out) {
        for (var key : new String[] { "call", "peer", "peerAddress", "verified", "direction", "number", "reason" }) {
            out.remove(key);
        }
    }

    @LuaFunction
    public final Object[] dial(IComputerAccess computer, String target) throws LuaException {
        return reply((service, engine) -> {
            requireUnlocked(engine, computer);
            // Not a human action: the microphone stays closed until a player takes up the call.
            return one(engine.phones().dial(engine.phones().hostId(pos), target, false));
        });
    }

    /** Every connection of the phone, as {@code {call, state, peer, verified, held, waiting, conference}}. */
    @LuaFunction
    public final Object[] calls(IComputerAccess computer) throws LuaException {
        return reply((service, engine) -> {
            requireRead(engine, computer);
            var out = new ArrayList<Object>();
            for (var call : engine.phones().calls(engine.phones().hostId(pos))) {
                var entry = new LinkedHashMap<String, Object>();
                entry.put("call", call.callId());
                entry.put("state", call.state().code());
                entry.put("peer", call.peer());
                entry.put("verified", call.verified());
                entry.put("held", call.held());
                entry.put("heldByPeer", call.heldByPeer());
                entry.put("waiting", call.waiting());
                entry.put("conference", call.conference());
                entry.put("congested", call.congested());
                out.add(entry);
            }
            return one(out);
        });
    }

    /** Only a player at the phone can resume it. */
    @LuaFunction
    public final Object[] hold(IComputerAccess computer, String call) throws LuaException {
        return reply((service, engine) -> {
            requireUnlocked(engine, computer);
            if (!engine.phones().hold(engine.phones().hostId(pos), call)) {
                throw new NetException("not_found", "no answered call with that id");
            }
            return one(true);
        });
    }

    /** Without an argument the call in front; with a call id that one. */
    @LuaFunction
    public final Object[] hangup(IComputerAccess computer, Optional<String> call) throws LuaException {
        return reply((service, engine) -> {
            requireUnlocked(engine, computer);
            var host = engine.phones().hostId(pos);
            if (call.isEmpty()) engine.phones().hangup(host);
            else if (!engine.phones().hangup(host, call.get())) throw new NetException("not_found", "no call with that id");
            return one(true);
        });
    }

    /** Gets the phone a number from {@code exchange}; {@code info} tells what came of it. */
    @LuaFunction(mainThread = true)
    public final Object[] signUp(IComputerAccess computer, String exchange) throws LuaException {
        return reply((service, engine) -> {
            ProgramAccess.requireManage(engine, computer.getID(), pos, "phone");
            budget.spend();
            if (exchange.isBlank()) throw new NetException("invalid", "name an exchange");
            PhoneScreens.of(service.server()).signUpDesk(service, pos, engine.phones().hostId(pos), exchange);
            return one(true);
        });
    }

    /** The recent calls, newest first: who and when, never what was said. */
    @LuaFunction(mainThread = true)
    public final Object[] recents(IComputerAccess computer) throws LuaException {
        return reply((service, engine) -> {
            ProgramAccess.requireManage(engine, computer.getID(), pos, "phone");
            var out = new ArrayList<Object>();
            for (var call : PhoneScreens.of(service.server()).deskRecents(pos)) {
                var row = new LinkedHashMap<String, Object>();
                row.put("id", call.id());
                row.put("peer", call.peer());
                row.put("direction", call.outgoing() ? "out" : "in");
                row.put("answered", call.answered());
                row.put("at", call.at() * 1000);
                row.put("seconds", call.seconds());
                row.put("verified", call.verified());
                out.add(row);
            }
            return one(out);
        });
    }

    @LuaFunction(mainThread = true)
    public final Object[] deleteRecent(IComputerAccess computer, int id) throws LuaException {
        return reply((service, engine) -> {
            ProgramAccess.requireManage(engine, computer.getID(), pos, "phone");
            budget.spend();
            if (!PhoneScreens.of(service.server()).deleteDeskRecent(pos, id)) {
                throw new NetException("not_found", "no recent call with that id");
            }
            return one(true);
        });
    }

    @LuaFunction(mainThread = true)
    public final Object[] clearRecents(IComputerAccess computer) throws LuaException {
        return reply((service, engine) -> {
            ProgramAccess.requireManage(engine, computer.getID(), pos, "phone");
            budget.spend();
            PhoneScreens.of(service.server()).clearDeskRecents(pos);
            return one(true);
        });
    }

    /**
     * The number and, with the password, its exchange and account. The signup of a number also needs the password.
     */
    @Override
    protected void facts(NetworkService service, NetEngine engine, IComputerAccess computer, Map<String, Object> out) {
        if (!mayLook(engine, computer)) return;
        int host = engine.phones().hostId(pos);
        var config = engine.phones().config(host);
        out.put("speaker", entity().speaker());
        for (var each : engine.builtinHost(pos).interfaces()) {
            if (each.up() && each.address() != null) {
                out.put("address", each.address().address().toString());
                break;
            }
        }
        boolean manage = engine.isUnlocked(computer.getID(), pos);
        if (config != null) {
            var registration = new LinkedHashMap<String, Object>();
            registration.put("number", config.number());
            if (config.domain() != null) registration.put("domain", config.domain());
            if (manage && config.exchange() != null) registration.put("exchange", config.exchange());
            if (manage && config.account() != null) registration.put("account", config.account());
            out.put("registration", registration);
        }
        if (manage) {
            var signup = PhoneScreens.of(service.server()).deskSignup(pos);
            if (!signup.isEmpty()) out.put("signup", signup);
        }
    }

    @Override
    protected Set<String> keys() {
        return Set.of("registration");
    }

    /** {@code registration = {number, domain?, exchange?, account?, password?}}, or false to remove the number. */
    @Override
    protected Setting settings(Map<?, ?> table) throws LuaException {
        boolean given = table.containsKey("registration");
        var wanted = given ? wanted(table.get("registration")) : null;
        return (service, engine, computer) -> {
            if (!given) return () -> {
            };
            requireUnlocked(engine, computer);
            var config = config(wanted);
            int host = engine.phones().hostId(pos);
            return () -> engine.phones().configure(host, config);
        };
    }

    /** The fields of a registration, checked for their types; null removes the number. */
    static Map<String, String> wanted(Object value) throws LuaException {
        if (Boolean.FALSE.equals(value)) return null;
        if (!(value instanceof Map<?, ?> table)) throw new LuaException("registration is a table, or false");
        var values = new LinkedHashMap<String, String>();
        for (var entry : table.entrySet()) {
            if (!(entry.getKey() instanceof String field) || !FIELDS.contains(field)) {
                throw new LuaException("unknown field " + entry.getKey());
            }
            if (!(entry.getValue() instanceof String text)) throw new LuaException("bad field " + field);
            values.put(field, text);
        }
        return values;
    }

    static PhoneConfig config(Map<String, String> values) {
        if (values == null) return null;
        if (!values.containsKey("number")) throw new NetException("invalid", "number is required");
        var password = values.get("password");
        return new PhoneConfig(values.get("number"), values.get("domain"), values.get("exchange"),
                values.get("account"), password == null ? null : password.getBytes(StandardCharsets.ISO_8859_1));
    }
}
