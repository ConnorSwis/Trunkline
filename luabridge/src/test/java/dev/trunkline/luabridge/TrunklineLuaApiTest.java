package dev.trunkline.luabridge;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class TrunklineLuaApiTest {
    @Test
    void exposesTheContractGlobalAndVersion() {
        var api = new TrunklineLuaApi();
        assertArrayEquals(new String[] { "trunkline" }, api.getNames());
        assertEquals(1, api.apiVersion());
    }
}
