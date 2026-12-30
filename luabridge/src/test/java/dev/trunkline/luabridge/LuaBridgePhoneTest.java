package dev.trunkline.luabridge;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dan200.computercraft.api.lua.IArguments;
import dan200.computercraft.api.lua.LuaException;
import dan200.computercraft.api.lua.LuaFunction;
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
import java.util.TreeSet;
import org.junit.jupiter.api.Test;

class LuaBridgePhoneTest {
    private final List<String> events = new ArrayList<>();
    private final NetEngine engine = new NetEngine(new NetLimits(), 1,
            (id, name, args) -> events.add(id + " " + name + " " + Arrays.deepToString(args)));
    private final TrunklineLuaApi first;
    private final TrunklineLuaApi second;
    private long tick;

    LuaBridgePhoneTest() {
        engine.put(NodeSpec.device(at(0, 0), NodeKind.ROUTER));
        engine.put(NodeSpec.device(at(1, 0), NodeKind.SWITCH));
        engine.put(NodeSpec.device(at(2, 0), NodeKind.NIC));
        engine.put(NodeSpec.device(at(1, 1), NodeKind.ACCESS_POINT, Map.of("ssid", "caf\u00e9", "key", "k\u00e9y")));
        engine.attachNic(1, "eth0", at(2, 0));
        engine.attachWireless(2, "wlan0", engine.newDeviceId(), at(5, 1));
        first = new TrunklineLuaApi(engine, 1);
        second = new TrunklineLuaApi(engine, 2);
        tick(20);
    }

    private static NodePos at(int x, int y) {
        return new NodePos("overworld", x, y, 0);
    }

    private void tick(int count) {
        for (int i = 0; i < count; i++) engine.tick(++tick);
    }

    private static IArguments args(Object... values) {
        return new ObjectArguments(values);
    }

    private static void failed(String code, Object[] result) {
        assertNull(result[0]);
        assertEquals(code, result[1], Arrays.toString(result));
    }

    /** A Lua string as CC hands it over: one char per byte. */
    private static String utf8(String text) {
        return new String(text.getBytes(StandardCharsets.UTF_8), StandardCharsets.ISO_8859_1);
    }

    private static Map<?, ?> state(TrunklineLuaApi api) throws LuaException {
        return (Map<?, ?>) api.phoneState(args())[0];
    }

    @Test
    void networksCanBeListedJoinedAndLeft() throws LuaException {
        var list = (List<?>) second.networks(args("wlan0"))[0];
        var network = (Map<?, ?>) list.getFirst();
        assertArrayEquals("caf\u00e9".getBytes(StandardCharsets.UTF_8), (byte[]) network.get("ssid"));
        assertEquals("ap", network.get("kind"));
        assertEquals(true, network.get("locked"));
        assertEquals(false, network.get("joined"));
        failed("denied", second.join(args("wlan0", utf8("caf\u00e9"), "nope")));
        failed("denied", second.join(args("wlan0", utf8("caf\u00e9"))));
        assertEquals(true, second.join(args("wlan0", utf8("caf\u00e9"), utf8("k\u00e9y")))[0]);
        tick(20);
        assertTrue(((Map<?, ?>) ((Map<?, ?>) second.interfaces(args())[0]).get("wlan0")).containsKey("address"));
        assertEquals(true, second.leave(args("wlan0"))[0]);
        failed("invalid", first.networks(args("eth0")));
        failed("not_found", second.join(args("wlan0", "elsewhere")));
        assertThrows(LuaException.class, () -> second.join(args("wlan0", 5.0)));
    }

    @Test
    void programsCanCallButNeverAnswer() throws LuaException {
        second.join(args("wlan0", utf8("caf\u00e9"), utf8("k\u00e9y")));
        tick(20);
        assertEquals("idle", state(first).get("state"));
        assertEquals("no_voice_mod", state(first).get("voice"));
        assertEquals(true, first.phoneConfigure(args(Map.of("number", "100")))[0]);
        assertEquals(true, second.phoneConfigure(args(Map.of("number", "200", "password", "x\u00ff")))[0]);
        var address = (String) ((Map<?, ?>) ((Map<?, ?>) second.interfaces(args())[0]).get("wlan0")).get("address");
        var call = (String) first.phoneDial(args("ip:" + address))[0];
        tick(5);
        assertEquals("ringing_out", state(first).get("state"));
        assertEquals("out", state(first).get("direction"));
        assertEquals(true, state(first).get("awaitingConsent"));
        assertEquals("ringing_in", state(second).get("state"));
        assertEquals("100", state(second).get("peer"));
        assertEquals(call, state(second).get("call"));
        assertTrue(events.contains("2 trunkline_phone [ringing_in, " + call + "]"), events.toString());
        failed("in_use", first.phoneDial(args("ip:" + address)));

        // The person answers with a native action; the program only sees the result.
        engine.phones().answer(2, call);
        tick(5);
        assertEquals("active", state(first).get("state"));
        assertEquals(false, engine.phones().activeCalls().getFirst().consented());
        assertEquals(true, first.phoneMute(args(true))[0]);
        assertEquals(true, state(first).get("muted"));
        assertEquals(true, first.phoneHangup(args())[0]);
        tick(5);
        assertEquals("ended", state(second).get("state"));
        assertEquals("hangup", state(second).get("reason"));
        assertTrue(events.contains("2 trunkline_phone [ended, " + call + ", hangup]"), events.toString());
        assertEquals(true, first.phoneConfigure(args())[0]);

        var functions = new TreeSet<String>();
        for (var method : TrunklineLuaApi.class.getMethods()) {
            if (method.isAnnotationPresent(LuaFunction.class) && method.getName().startsWith("phone")) {
                functions.add(method.getName());
            }
        }
        assertEquals(new TreeSet<>(List.of("phoneCalls", "phoneConfigure", "phoneDial", "phoneHangup", "phoneHold", "phoneMute",
                        "phoneState")),
                functions);
    }

    @Test
    void badPhoneArgumentsAreRefused() throws LuaException {
        failed("invalid", first.phoneConfigure(args(Map.of())));
        failed("invalid", first.phoneConfigure(args(Map.of("number", "a b"))));
        assertThrows(LuaException.class, () -> first.phoneConfigure(args(Map.of("number", 100.0))));
        assertThrows(LuaException.class, () -> first.phoneConfigure(args(Map.of("number", "1", "consent", "yes"))));
        assertThrows(LuaException.class, () -> first.phoneDial(args(100.0)));
        assertThrows(LuaException.class, () -> first.phoneMute(args("yes")));
        failed("invalid", first.phoneDial(args("ip:nowhere")));
        var alone = new TrunklineLuaApi();
        failed("no_address", alone.phoneDial(args("ip:10.0.0.1")));
        assertEquals("idle", state(alone).get("state"));
        assertEquals(true, alone.phoneHangup(args())[0]);
    }
}
