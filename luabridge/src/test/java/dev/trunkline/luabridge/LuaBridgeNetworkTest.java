package dev.trunkline.luabridge;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dan200.computercraft.api.lua.IArguments;
import dan200.computercraft.api.lua.LuaException;
import dan200.computercraft.api.lua.ObjectArguments;
import dev.trunkline.core.engine.NetEngine;
import dev.trunkline.core.engine.NetLimits;
import dev.trunkline.core.graph.NodeKind;
import dev.trunkline.core.graph.NodePos;
import dev.trunkline.core.graph.NodeSpec;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class LuaBridgeNetworkTest {
    private final List<String> events = new ArrayList<>();
    private final NetEngine engine = new NetEngine(new NetLimits(), 1,
            (id, name, args) -> events.add(id + " " + name + " " + Arrays.deepToString(args)));
    private final TrunklineLuaApi first;
    private final TrunklineLuaApi second;
    private long tick;

    LuaBridgeNetworkTest() {
        engine.put(NodeSpec.device(at(0), NodeKind.ROUTER));
        engine.put(NodeSpec.device(at(1), NodeKind.SWITCH));
        engine.put(NodeSpec.device(at(2), NodeKind.NIC));
        engine.put(NodeSpec.device(new NodePos("overworld", 1, 1, 0), NodeKind.NIC));
        engine.attachNic(1, "eth0", at(2));
        engine.attachNic(2, "eth0", new NodePos("overworld", 1, 1, 0));
        first = new TrunklineLuaApi(engine, 1);
        second = new TrunklineLuaApi(engine, 2);
        tick(20);
    }

    private static NodePos at(int x) {
        return new NodePos("overworld", x, 0, 0);
    }

    private void tick(int count) {
        for (int i = 0; i < count; i++) engine.tick(++tick);
    }

    private static IArguments args(Object... values) {
        return new ObjectArguments(values);
    }

    private static Map<?, ?> eth0(TrunklineLuaApi api) throws LuaException {
        return (Map<?, ?>) ((Map<?, ?>) api.interfaces(args())[0]).get("eth0");
    }

    private static void failed(String code, Object[] result) {
        assertNull(result[0]);
        assertEquals(code, result[1], Arrays.toString(result));
    }

    private static byte[] allBytes() {
        var out = new byte[256];
        for (int i = 0; i < 256; i++) out[i] = (byte) i;
        return out;
    }

    /** A Lua string as CC hands it over: one char per byte. */
    private static String binary(byte[] bytes) {
        return new String(bytes, StandardCharsets.ISO_8859_1);
    }

    @Test
    void theServersHomepageIsSuggestedWhereTheNetworkSuggestsNone() throws LuaException {
        assertFalse(eth0(first).containsKey("suggest"));
        engine.homeFallback("http://start.craft/");
        var suggest = (Map<?, ?>) eth0(first).get("suggest");
        assertEquals("http://start.craft/", suggest.get("home"));
        assertEquals("", suggest.get("search"));
    }

    @Test
    void interfacesAndRoutesDescribeTheComputer() throws LuaException {
        var info = eth0(first);
        assertEquals("wired", info.get("kind"));
        assertEquals(true, info.get("up"));
        assertEquals("dhcp", info.get("mode"));
        assertEquals(24, info.get("prefix"));
        assertEquals("10.0.1.1", info.get("gateway"));
        assertEquals(List.of("10.255.0.53"), info.get("dns"));
        assertTrue((Long) info.get("leaseExpires") > 3000);
        assertEquals(2, ((List<?>) first.routes(args())[0]).size());
        assertEquals(true, first.addRoute(args("10.5.0.0/16", "10.0.1.1"))[0]);
        failed("exists", first.addRoute(args("10.5.0.0/16", "10.0.1.1", 2.0)));
        failed("unreachable", first.addRoute(args("10.6.0.0/16", "10.9.9.9")));
        failed("invalid", first.addRoute(args("10.5.0.0", "10.0.1.1")));
        assertEquals(true, first.removeRoute(args("10.5.0.0/16"))[0]);
        assertTrue(events.stream().anyMatch(e -> e.startsWith("1 trunkline_link [eth0, true")), events.toString());
    }

    @Test
    void datagramsAreByteSafe() throws LuaException {
        var server = second.datagramOpen(args(9.0));
        assertEquals(9, server[1]);
        var client = first.datagramOpen(args());
        var address = (String) eth0(second).get("address");
        assertEquals(true, first.datagramSend(args(((Number) client[0]).doubleValue(), address, 9.0, binary(allBytes())))[0]);
        failed("empty", second.datagramReceive(args(server[0])));
        tick(3);
        var received = second.datagramReceive(args(server[0]));
        assertEquals(eth0(first).get("address"), received[0]);
        assertEquals(client[1], received[1]);
        assertArrayEquals(allBytes(), (byte[]) received[2]);
    }

    @Test
    void streamsWorkEndToEnd() throws LuaException {
        var listener = second.listen(args(80.0))[0];
        var client = first.connect(args(eth0(second).get("address"), 80.0))[0];
        failed("empty", second.accept(args(listener)));
        tick(3);
        var accepted = second.accept(args(listener));
        assertEquals(eth0(first).get("address"), accepted[1]);
        assertTrue(events.contains("1 trunkline_connected [" + client + "]"), events.toString());
        assertEquals(256, first.send(args(client, binary(allBytes())))[0]);
        assertEquals(true, first.shutdownSocket(args(client))[0]);
        tick(3);
        assertArrayEquals(Arrays.copyOf(allBytes(), 10), (byte[]) second.receive(args(accepted[0], 10.0))[0]);
        assertArrayEquals(Arrays.copyOfRange(allBytes(), 10, 256), (byte[]) second.receive(args(accepted[0]))[0]);
        failed("closed", second.receive(args(accepted[0])));
        var info = (Map<?, ?>) second.socket(args(accepted[0]))[0];
        assertEquals("stream", info.get("type"));
        assertEquals(80, info.get("localPort"));
        assertEquals(2, ((List<?>) second.sockets(args())[0]).size());
        assertEquals(true, second.close(args(accepted[0]))[0]);
        failed("closed", second.close(args(accepted[0])));
        failed("invalid", second.send(args(listener, "x")));
    }

    @Test
    void wrongTypesThrowAndBadValuesReturnCodes() throws LuaException {
        assertThrows(LuaException.class, () -> first.connect(args(5.0, 80.0)));
        assertThrows(LuaException.class, () -> first.connect(args("10.0.0.1", "80")));
        assertThrows(LuaException.class, () -> first.connect(args("10.0.0.1", 80.5)));
        assertThrows(LuaException.class, () -> first.connect(args("10.0.0.1", Double.NaN)));
        assertThrows(LuaException.class, () -> first.connect(args("10.0.0.1", 80.0, "extra")));
        assertThrows(LuaException.class, () -> first.send(args(1.0)));
        assertThrows(LuaException.class, () -> first.send(args(1.0, 7.0)));
        assertThrows(LuaException.class, () -> first.configure(args("eth0", "dhcp")));
        assertThrows(LuaException.class, () -> first.configure(args("eth0", Map.of("mode", "dhcp", "mtu", 9.0))));
        assertThrows(LuaException.class, () -> first.configure(args("eth0", Map.of("mode", 1.0))));
        failed("invalid", first.connect(args("example", 80.0)));
        failed("invalid", first.connect(args("10.0.0.1", 0.0)));
        failed("invalid", first.datagramOpen(args(0.0)));
        failed("closed", first.receive(args(99.0)));
        failed("not_found", first.renew(args("wlan0")));
        failed("invalid", first.configure(args("eth0", Map.of("mode", "static"))));
        failed("invalid", first.configure(args("eth0", Map.of("mode", "auto"))));
        failed("invalid", first.ping(args("10.0.1.1", 0.0)));
    }

    @Test
    void staticConfigurationAndPingAndTrace() throws LuaException {
        assertEquals(true, first.configure(args("eth0",
                Map.of("mode", "static", "address", "10.0.1.200/24", "gateway", "10.0.1.1", "dns", Map.of(1.0, "10.0.1.1"))))[0]);
        assertEquals("static", eth0(first).get("mode"));
        assertEquals(List.of("10.0.1.1"), eth0(first).get("dns"));
        var ping = first.ping(args("10.0.1.1"))[0];
        var trace = first.trace(args("10.0.1.1"))[0];
        tick(5);
        assertTrue(events.contains("1 trunkline_ping [" + ping + ", true, 100, 10.0.1.1]"), events.toString());
        assertTrue(events.stream().anyMatch(e -> e.startsWith("1 trunkline_trace [" + trace + ", [{address=10.0.1.1")),
                events.toString());
        assertEquals(true, first.configure(args("eth0", Map.of("mode", "dhcp")))[0]);
        assertEquals(true, first.release(args("eth0"))[0]);
        failed("no_address", first.ping(args("10.0.1.1")));
        assertEquals(true, first.renew(args("eth0"))[0]);
    }

    @Test
    void shutdownDropsSocketsAndProvisionAndLimitsAreReadable() throws LuaException {
        first.listen(args(80.0));
        first.shutdown();
        first.startup();
        assertTrue(((List<?>) first.sockets(args())[0]).isEmpty());
        assertNull(first.provision(args())[0]);
        engine.setProvision(1, "router-demo", Map.of("name", "a"));
        assertEquals(Map.of("role", "router-demo", "config", Map.of("name", "a")), first.provision(args())[0]);
        assertEquals(64, ((Map<?, ?>) first.limits(args())[0]).get("maxSockets"));
    }

    @Test
    void cryptoIsByteSafeStrictAndRateLimited() throws LuaException {
        var crypto = first.cryptoApi();
        var pair = crypto.ed25519KeyPair(args());
        var seed = binary((byte[]) pair[0]);
        var pub = binary((byte[]) pair[1]);
        var message = binary(allBytes());
        var signature = binary((byte[]) crypto.ed25519Sign(args(seed, message))[0]);
        assertEquals(true, crypto.ed25519Verify(args(pub, message, signature))[0]);
        assertEquals(false, crypto.ed25519Verify(args(pub, "other", signature))[0]);
        failed("invalid", crypto.ed25519Sign(args("short", message)));
        var hex = (String) crypto.toHex(args(message))[0];
        assertArrayEquals(allBytes(), (byte[]) crypto.fromHex(args(hex))[0]);
        failed("invalid", crypto.fromHex(args("zz")));
        assertEquals(32, ((byte[]) crypto.sha256(args(message))[0]).length);
        assertEquals(32, ((byte[]) crypto.hmacSha256(args("", message))[0]).length);
        assertEquals(true, crypto.equals(args(message, message))[0]);
        assertEquals(16, ((byte[]) crypto.randomBytes(args(16.0))[0]).length);
        failed("invalid", crypto.randomBytes(args(-1.0)));
        assertThrows(LuaException.class, () -> crypto.sha256(args(1.0)));
        assertEquals(32, ((byte[]) crypto.passwordHash(args("pw", "salt", 200_000.0))[0]).length);
        failed("rate_limited", crypto.passwordHash(args("pw", "salt", 1000.0)));
        failed("invalid", crypto.passwordHash(args("pw", "salt", 0.0)));
        tick(5);
        assertEquals(32, ((byte[]) crypto.passwordHash(args("pw", "salt", 1000.0))[0]).length);
    }
}
