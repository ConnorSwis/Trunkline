package dev.trunkline.luabridge;

import static dev.trunkline.luabridge.Args.absent;
import static dev.trunkline.luabridge.Args.atMost;
import static dev.trunkline.luabridge.Args.bytes;
import static dev.trunkline.luabridge.Args.integer;
import static dev.trunkline.luabridge.Args.optInteger;
import static dev.trunkline.luabridge.Args.reply;

import dan200.computercraft.api.lua.IArguments;
import dan200.computercraft.api.lua.ILuaAPI;
import dan200.computercraft.api.lua.LuaException;
import dan200.computercraft.api.lua.LuaFunction;
import dev.trunkline.core.LuaValues;
import dev.trunkline.core.Trunkline;
import dev.trunkline.core.addr.Cidr;
import dev.trunkline.core.addr.Ip4;
import dev.trunkline.core.engine.NetEngine;
import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.engine.NetLimits;
import dev.trunkline.core.host.HostStack;
import dev.trunkline.core.host.InterfaceInfo;
import dev.trunkline.core.host.SocketInfo;
import dev.trunkline.core.phone.PhoneConfig;
import dev.trunkline.core.router.Suggestions;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The {@code trunkline} Lua global (docs/LUA_API.md). Nothing here blocks. The computer's
 * identity is fixed at construction, so programs cannot act for another computer.
 */
public final class TrunklineLuaApi implements ILuaAPI {
    private final NetEngine engine;
    private final int computerId;
    private final HostStack host;

    /** A computer with no network: its own empty engine, so it has no interfaces. */
    public TrunklineLuaApi() {
        this(new NetEngine(new NetLimits(), 0, (id, name, args) -> {
        }), 0);
    }

    public TrunklineLuaApi(NetEngine engine, int computerId) {
        this.engine = engine;
        this.computerId = computerId;
        this.host = engine.host(computerId);
    }

    @Override
    public String[] getNames() {
        return new String[] { "trunkline" };
    }

    @Override
    public void startup() {
        host.start();
    }

    @Override
    public void shutdown() {
        host.stop();
    }

    private static Object[] ok() {
        return new Object[] { true };
    }

    private static Object[] one(Object value) {
        return new Object[] { LuaValues.fresh(value) };
    }

    @LuaFunction
    public final int apiVersion() {
        return Trunkline.API_VERSION;
    }

    /** Backs {@code trunkline.crypto}, which rom/apis/trunkline_core.lua assigns. */
    @LuaFunction
    public final CryptoLuaApi cryptoApi() {
        return new CryptoLuaApi(engine, computerId);
    }

    /** Backs {@code trunkline.secure}, attached the same way. */
    @LuaFunction
    public final SecureLuaApi secureApi() {
        return new SecureLuaApi(host);
    }

    // ---- interfaces and routes ----

    @LuaFunction
    public final Object[] interfaces(IArguments args) throws LuaException {
        atMost(args, 0);
        var out = new LinkedHashMap<String, Object>();
        for (var info : host.interfaces()) {
            var one = table(info);
            var suggested = engine.suggestionFor(info.deviceId());
            // As on a phone: the server's homepage where the network suggests none.
            var home = suggested.home().isEmpty() ? engine.homeFallback() : suggested.home();
            if (!suggested.equals(Suggestions.Suggestion.NONE) || !home.isEmpty()) {
                var suggest = new LinkedHashMap<String, Object>();
                suggest.put("home", home);
                suggest.put("search", suggested.search());
                suggest.put("directory", suggested.directory());
                one.put("suggest", suggest);
            }
            out.put(info.name(), one);
        }
        return one(out);
    }

    private static Map<String, Object> table(InterfaceInfo info) {
        var out = new LinkedHashMap<String, Object>();
        out.put("name", info.name());
        out.put("kind", info.wireless() ? "wireless" : "wired");
        out.put("up", info.up());
        out.put("deviceId", info.deviceId().toString());
        out.put("mode", info.staticMode() ? "static" : "dhcp");
        if (info.address() != null) {
            out.put("address", info.address().address().toString());
            out.put("prefix", info.address().prefix());
        }
        if (info.gateway() != null) out.put("gateway", info.gateway().toString());
        if (info.portal() != null) out.put("portal", info.portal());
        if (info.restricted()) out.put("restricted", true);
        if (info.serving() != null) {
            out.put("service", info.serving().state());
            // Not "up": that says whether the interface is.
            if (info.serving().down() > 0) out.put("downLimit", info.serving().down());
            if (info.serving().up() > 0) out.put("upLimit", info.serving().up());
        }
        out.put("dns", info.dns().stream().map(Ip4::toString).toList());
        if (info.leaseSeconds() != null) out.put("leaseExpires", info.leaseSeconds());
        out.put("rxPackets", info.rxPackets());
        out.put("txPackets", info.txPackets());
        out.put("rxBytes", info.rxBytes());
        out.put("txBytes", info.txBytes());
        out.put("drops", info.drops());
        if (info.reason() != null) out.put("reason", info.reason());
        return out;
    }

    @LuaFunction
    public final Object[] configure(IArguments args) throws LuaException {
        atMost(args, 2);
        var name = args.getString(0);
        var config = args.getTable(1);
        for (var key : config.keySet()) {
            if (!(key instanceof String k && List.of("mode", "address", "gateway", "dns").contains(k))) {
                throw new LuaException("bad argument #2 (unknown field " + key + ")");
            }
        }
        var mode = field(config, "mode");
        return reply(() -> {
            if ("dhcp".equals(mode)) {
                if (config.size() > 1) throw new NetException("invalid", "dhcp mode takes no other settings");
                host.configureDhcp(name);
            } else if ("static".equals(mode)) {
                var address = field(config, "address");
                if (address == null) throw new NetException("invalid", "static mode needs an address");
                var gateway = field(config, "gateway");
                host.configureStatic(name, Cidr.parse(address), gateway == null ? null : Ip4.parse(gateway),
                        dnsList(config.get("dns")));
            } else {
                throw new NetException("invalid", "mode must be dhcp or static");
            }
            return ok();
        });
    }

    private static String field(Map<?, ?> table, String key) throws LuaException {
        var value = table.get(key);
        if (value == null) return null;
        if (value instanceof String s) return s;
        throw new LuaException("bad field " + key + " (string expected)");
    }

    private static List<Ip4> dnsList(Object value) throws LuaException {
        if (value == null) return List.of();
        if (!(value instanceof Map<?, ?> map)) throw new LuaException("bad field dns (table expected)");
        var out = new ArrayList<Ip4>();
        for (int i = 1; i <= map.size(); i++) {
            if (!(map.get((double) i) instanceof String s)) throw new LuaException("bad field dns (list of strings expected)");
            out.add(Ip4.parse(s));
        }
        return out;
    }

    @LuaFunction
    public final Object[] renew(IArguments args) throws LuaException {
        atMost(args, 1);
        var name = args.getString(0);
        return reply(() -> {
            host.renew(name);
            return ok();
        });
    }

    @LuaFunction
    public final Object[] release(IArguments args) throws LuaException {
        atMost(args, 1);
        var name = args.getString(0);
        return reply(() -> {
            host.release(name);
            return ok();
        });
    }

    @LuaFunction
    public final Object[] routes(IArguments args) throws LuaException {
        atMost(args, 0);
        return one(host.routes().stream().map(route -> {
            var out = new LinkedHashMap<String, Object>();
            out.put("prefix", route.prefix().toString());
            if (route.gateway() != null) out.put("gateway", route.gateway().toString());
            out.put("interface", route.interfaceName());
            out.put("metric", route.metric());
            out.put("source", route.source());
            return out;
        }).toList());
    }

    @LuaFunction
    public final Object[] addRoute(IArguments args) throws LuaException {
        atMost(args, 3);
        var destination = args.getString(0);
        var gateway = args.getString(1);
        int metric = optInteger(args, 2, 1);
        return reply(() -> {
            host.addRoute(Cidr.parse(destination), Ip4.parse(gateway), metric);
            return ok();
        });
    }

    @LuaFunction
    public final Object[] removeRoute(IArguments args) throws LuaException {
        atMost(args, 1);
        var text = args.getString(0);
        return reply(() -> {
            host.removeRoute(Cidr.parse(text));
            return ok();
        });
    }

    // ---- sockets ----

    @LuaFunction
    public final Object[] datagramOpen(IArguments args) throws LuaException {
        atMost(args, 1);
        boolean any = absent(args, 0);
        int port = any ? 0 : integer(args, 0);
        return reply(() -> {
            if (!any && (port < 1 || port > 65535)) throw new NetException("invalid", "port must be 1..65535");
            var opened = host.datagramOpen(port);
            return new Object[] { opened.id(), opened.port() };
        });
    }

    @LuaFunction
    public final Object[] datagramSend(IArguments args) throws LuaException {
        atMost(args, 4);
        int sid = integer(args, 0);
        var to = args.getString(1);
        int port = integer(args, 2);
        var data = bytes(args, 3);
        return reply(() -> {
            host.datagramSend(sid, Ip4.parse(to), port, data);
            return ok();
        });
    }

    @LuaFunction
    public final Object[] datagramReceive(IArguments args) throws LuaException {
        atMost(args, 1);
        int sid = integer(args, 0);
        return reply(() -> {
            var next = host.datagramReceive(sid);
            if (next == null) return new Object[] { null, "empty" };
            return new Object[] { next.address().toString(), next.port(), next.data() };
        });
    }

    @LuaFunction
    public final Object[] connect(IArguments args) throws LuaException {
        atMost(args, 2);
        var to = args.getString(0);
        int port = integer(args, 1);
        return reply(() -> one(host.connect(Ip4.parse(to), port)));
    }

    @LuaFunction
    public final Object[] listen(IArguments args) throws LuaException {
        atMost(args, 2);
        int port = integer(args, 0);
        int backlog = optInteger(args, 1, engine.limits().defaultBacklog);
        return reply(() -> one(host.listen(port, backlog)));
    }

    @LuaFunction
    public final Object[] accept(IArguments args) throws LuaException {
        atMost(args, 1);
        int sid = integer(args, 0);
        return reply(() -> {
            var accepted = host.accept(sid);
            if (accepted == null) return new Object[] { null, "empty" };
            return new Object[] { accepted.id(), accepted.address().toString(), accepted.port() };
        });
    }

    @LuaFunction
    public final Object[] send(IArguments args) throws LuaException {
        atMost(args, 2);
        int sid = integer(args, 0);
        var data = bytes(args, 1);
        return reply(() -> one(host.send(sid, data)));
    }

    @LuaFunction
    public final Object[] receive(IArguments args) throws LuaException {
        atMost(args, 2);
        int sid = integer(args, 0);
        int max = optInteger(args, 1, Integer.MAX_VALUE);
        return reply(() -> {
            var data = host.receive(sid, max);
            return data == null ? new Object[] { null, "empty" } : one(data);
        });
    }

    @LuaFunction("shutdown")
    public final Object[] shutdownSocket(IArguments args) throws LuaException {
        atMost(args, 1);
        int sid = integer(args, 0);
        return reply(() -> {
            host.shutdown(sid);
            return ok();
        });
    }

    @LuaFunction
    public final Object[] close(IArguments args) throws LuaException {
        atMost(args, 1);
        int sid = integer(args, 0);
        return reply(() -> {
            host.close(sid);
            return ok();
        });
    }

    private static Map<String, Object> table(SocketInfo info) {
        var out = new LinkedHashMap<String, Object>();
        out.put("type", info.type());
        out.put("state", info.state());
        out.put("localAddress", info.localAddress().toString());
        out.put("localPort", info.localPort());
        if (info.remoteAddress() != null) {
            out.put("remoteAddress", info.remoteAddress().toString());
            out.put("remotePort", info.remotePort());
        }
        out.put("readable", info.readable());
        out.put("writable", info.writable());
        if (info.secure() != null) out.put("secure", info.secure());
        if (info.serverName() != null) out.put("serverName", info.serverName());
        return out;
    }

    @LuaFunction
    public final Object[] socket(IArguments args) throws LuaException {
        atMost(args, 1);
        int sid = integer(args, 0);
        return reply(() -> one(table(host.socket(sid))));
    }

    @LuaFunction
    public final Object[] sockets(IArguments args) throws LuaException {
        atMost(args, 0);
        return one(host.sockets().stream().map(info -> {
            var out = table(info);
            out.put("id", info.id());
            return out;
        }).toList());
    }

    // ---- wireless networks ----

    /** Network names and keys are UTF-8 on the wire, so that they match what was typed into a block. */
    private static String text(IArguments args, int index) throws LuaException {
        return new String(bytes(args, index), StandardCharsets.UTF_8);
    }

    @LuaFunction
    public final Object[] networks(IArguments args) throws LuaException {
        atMost(args, 1);
        var name = args.getString(0);
        return reply(() -> one(host.networks(name).stream().map(network -> {
            var out = new LinkedHashMap<String, Object>();
            out.put("ssid", network.ssid().getBytes(StandardCharsets.UTF_8));
            out.put("kind", network.kind());
            out.put("locked", network.locked());
            out.put("distance", network.distance());
            out.put("joined", network.joined());
            out.put("signal", network.signal());
            if (network.carrier() != null) out.put("carrier", network.carrier());
            return out;
        }).toList()));
    }

    @LuaFunction
    public final Object[] join(IArguments args) throws LuaException {
        atMost(args, 3);
        var name = args.getString(0);
        var ssid = text(args, 1);
        var key = absent(args, 2) ? "" : text(args, 2);
        return reply(() -> {
            host.join(name, ssid, key);
            return ok();
        });
    }

    @LuaFunction
    public final Object[] leave(IArguments args) throws LuaException {
        atMost(args, 1);
        var name = args.getString(0);
        return reply(() -> {
            host.leave(name);
            return ok();
        });
    }

    // ---- the computer's own telephone ----
    // Nothing here answers a call or grants consent: only a person can, through a native action.

    @LuaFunction
    public final Object[] phoneConfigure(IArguments args) throws LuaException {
        atMost(args, 1);
        if (absent(args, 0)) {
            return reply(() -> {
                engine.phones().configure(computerId, null);
                return ok();
            });
        }
        var config = args.getTable(0);
        for (var key : config.keySet()) {
            if (!(key instanceof String k && PHONE_FIELDS.contains(k))) {
                throw new LuaException("bad argument #1 (unknown field " + key + ")");
            }
        }
        var number = field(config, "number");
        var domain = field(config, "domain");
        var exchange = field(config, "exchange");
        var account = field(config, "account");
        var password = field(config, "password");
        return reply(() -> {
            if (number == null) throw new NetException("invalid", "number is required");
            engine.phones().configure(computerId,
                    new PhoneConfig(number, domain, exchange, account, password == null ? null : rawBytes(password)));
            return ok();
        });
    }

    private static final List<String> PHONE_FIELDS = List.of("number", "domain", "exchange", "account", "password");

    /** A string from a Lua table holds one char per byte. */
    private static byte[] rawBytes(String text) {
        if (text.chars().anyMatch(c -> c > 255)) throw new NetException("invalid", "not a byte string");
        return text.getBytes(StandardCharsets.ISO_8859_1);
    }

    @LuaFunction
    public final Object[] phoneState(IArguments args) throws LuaException {
        atMost(args, 0);
        var status = engine.phones().status(computerId);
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
        out.put("voice", engine.phones().voiceStatusOf(computerId));
        if (status.reason() != null) out.put("reason", status.reason());
        return one(out);
    }

    @LuaFunction
    public final Object[] phoneDial(IArguments args) throws LuaException {
        atMost(args, 1);
        var target = args.getString(0);
        return reply(() -> one(engine.phones().dial(computerId, target, false)));
    }

    /** Every connection of the phone. Read only, like the hold below: no program resumes or joins a call. */
    @LuaFunction
    public final Object[] phoneCalls(IArguments args) throws LuaException {
        atMost(args, 0);
        var out = new ArrayList<Object>();
        for (var call : engine.phones().calls(computerId)) {
            var entry = new LinkedHashMap<String, Object>();
            entry.put("call", call.callId());
            entry.put("state", call.state().code());
            entry.put("peer", call.peer());
            entry.put("verified", call.verified());
            entry.put("held", call.held());
            entry.put("heldByPeer", call.heldByPeer());
            entry.put("waiting", call.waiting());
            entry.put("conference", call.conference());
            out.add(entry);
        }
        return one(out);
    }

    /** Puts a call on hold; only the person holding the phone can resume it. */
    @LuaFunction
    public final Object[] phoneHold(IArguments args) throws LuaException {
        atMost(args, 1);
        var call = args.getString(0);
        return reply(() -> {
            if (!engine.phones().hold(computerId, call)) throw new NetException("not_found", "no answered call with that id");
            return ok();
        });
    }

    /** Without an argument the call in front; with a call id that one. */
    @LuaFunction
    public final Object[] phoneHangup(IArguments args) throws LuaException {
        atMost(args, 1);
        var call = args.count() == 0 || args.get(0) == null ? null : args.getString(0);
        return reply(() -> {
            if (call == null) engine.phones().hangup(computerId);
            else if (!engine.phones().hangup(computerId, call)) throw new NetException("not_found", "no call with that id");
            return ok();
        });
    }

    @LuaFunction
    public final Object[] phoneMute(IArguments args) throws LuaException {
        atMost(args, 1);
        boolean muted = args.getBoolean(0);
        return reply(() -> {
            engine.phones().programMute(computerId, muted);
            return ok();
        });
    }

    // ---- diagnostics and settings ----

    @LuaFunction
    public final Object[] ping(IArguments args) throws LuaException {
        atMost(args, 2);
        var to = args.getString(0);
        int ttl = optInteger(args, 1, engine.limits().ttl);
        return reply(() -> one(host.ping(Ip4.parse(to), ttl)));
    }

    @LuaFunction
    public final Object[] trace(IArguments args) throws LuaException {
        atMost(args, 1);
        var to = args.getString(0);
        return reply(() -> one(host.trace(Ip4.parse(to))));
    }

    @LuaFunction
    public final Object[] provision(IArguments args) throws LuaException {
        atMost(args, 0);
        return one(host.provision());
    }

    @LuaFunction
    public final Object[] limits(IArguments args) throws LuaException {
        atMost(args, 0);
        return one(engine.limits().describe());
    }
}
