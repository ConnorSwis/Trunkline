package dev.trunkline.luabridge;

import static org.junit.jupiter.api.Assertions.assertTrue;

import dan200.computercraft.api.lua.LuaException;
import dan200.computercraft.api.lua.ObjectArguments;
import dev.trunkline.core.engine.NetEngine;
import dev.trunkline.core.engine.NetLimits;
import dev.trunkline.core.graph.NodeKind;
import dev.trunkline.core.graph.NodePos;
import dev.trunkline.core.graph.NodeSpec;
import dev.trunkline.core.phone.PhoneState;
import org.junit.jupiter.api.Test;

class MuteAuditTest {
    private long tick;

    private static NodePos at(int x) {
        return new NodePos("overworld", x, 0, 0);
    }

    @Test
    void aProgramCannotClearTheMuteAPersonSet() throws LuaException {
        var engine = new NetEngine(new NetLimits(), 1, (id, name, args) -> {
        });
        engine.put(NodeSpec.device(at(0), NodeKind.ROUTER));
        engine.put(NodeSpec.device(at(1), NodeKind.SWITCH));
        engine.put(NodeSpec.device(at(2), NodeKind.SWITCH));
        engine.put(new NodeSpec(new NodePos("overworld", 1, 1, 0), NodeKind.NIC, dev.trunkline.core.graph.Medium.NONE, 63,
                java.util.Map.of()));
        engine.put(NodeSpec.device(new NodePos("overworld", 2, 1, 0), NodeKind.NIC));
        engine.attachNic(1, "eth0", new NodePos("overworld", 1, 1, 0));
        engine.attachNic(2, "eth0", new NodePos("overworld", 2, 1, 0));
        var first = new TrunklineLuaApi(engine, 1);
        new TrunklineLuaApi(engine, 2);
        for (int i = 0; i < 40; i++) engine.tick(++tick);
        var phones = engine.phones();
        var address = engine.host(2).interfaces().getFirst().address().address();
        var call = phones.dial(1, "ip:" + address, true);
        // The second computer's phone listens once something has used it.
        phones.configure(2, new dev.trunkline.core.phone.PhoneConfig("2", null, null, null, null));
        for (int i = 0; i < 100 && phones.status(2).state() != PhoneState.RINGING_IN; i++) engine.tick(++tick);
        assertTrue(phones.answer(2, call));
        for (int i = 0; i < 40; i++) engine.tick(++tick);
        phones.mute(1, true);
        first.phoneMute(new ObjectArguments(false));
        var active = phones.activeCalls().getFirst();
        var mine = active.first().hostId() == 1 ? active.first() : active.second();
        assertTrue(mine.muted(), "the program reopened the microphone");
        assertTrue(phones.status(1).muted());
        phones.mute(1, false);
        first.phoneMute(new ObjectArguments(true));
        assertTrue(phones.status(1).muted(), "a program may mute");
    }
}
