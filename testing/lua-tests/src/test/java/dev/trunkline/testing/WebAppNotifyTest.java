package dev.trunkline.testing;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import dev.trunkline.luabridge.TrunklineLuaApi;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DynamicNode;
import org.junit.jupiter.api.TestFactory;

/** The site side of web app notices ({@code trunkline.notify}) on a real CC computer. */
class WebAppNotifyTest {
    @TestFactory
    List<DynamicNode> notices() {
        List<DynamicNode> cases = new ArrayList<>();
        try (var world = new LuaWorld(LuaWorld.exampleRom())) {
            var node = world.computer(1).addApi(new TrunklineLuaApi()).run(
                    PureLuaTest.resource("support/suite.lua") + "\n"
                            + "MANIFEST = [==[" + PureLuaTest.resource("notify-manifest.json") + "]==]\n"
                            + PureLuaTest.resource("suites/notify.lua"));
            world.runPrograms(Duration.ofSeconds(60));
            for (var i = 1; node.value("case%03d".formatted(i)) != null; i++) {
                var failure = node.value("fail%03d".formatted(i));
                cases.add(dynamicTest((String) node.value("case%03d".formatted(i)), () -> assertNull(failure)));
            }
        }
        assertFalse(cases.isEmpty(), "the suite ran no cases");
        return cases;
    }
}
