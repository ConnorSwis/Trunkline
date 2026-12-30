package dev.trunkline.testing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import dev.trunkline.core.graph.NodeKind;
import dev.trunkline.luabridge.TrunklineLuaApi;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

/** The exchange's tools, the print queue, and printing from one computer on another. */
class PrintTest {
    @TestFactory
    Stream<DynamicNode> exchangeTools() {
        return suite("suites/pbx_tools.lua");
    }

    @TestFactory
    Stream<DynamicNode> printQueue() {
        return suite("suites/print.lua");
    }

    private static Stream<DynamicNode> suite(String name) {
        List<DynamicNode> cases = new ArrayList<>();
        try (var world = new LuaWorld(LuaWorld.exampleRom())) {
            var node = world.computer(1).addApi(new TrunklineLuaApi())
                    .run(PureLuaTest.resource("support/suite.lua") + "\n" + PureLuaTest.resource(name));
            world.runPrograms(Duration.ofSeconds(180));
            for (var i = 1; node.value("case%03d".formatted(i)) != null; i++) {
                var failure = node.value("fail%03d".formatted(i));
                cases.add(dynamicTest((String) node.value("case%03d".formatted(i)), () -> assertNull(failure)));
            }
        }
        assertFalse(cases.isEmpty(), "no cases ran");
        return cases.stream();
    }

    // A printer on the computer's left side, kept in a file so that it survives a reboot.
    private static final String PRINTER = """
            local function load()
              local h = fs.open('/printer', 'r')
              if not h then return { paper = 0, tray = {} } end
              local state = textutils.unserialise(h.readAll()) h.close()
              return state
            end
            local state = load()
            local function keep() local h = fs.open('/printer', 'w') h.write(textutils.serialise(state)) h.close() end
            local function started() if not state.page then error('Page not started', 0) end end
            local device = {
              newPage = function() if state.paper == 0 then return false end
                state.paper, state.page, state.y = state.paper - 1, {}, 1 keep() return true end,
              getPageSize = function() started() return 25, 21 end,
              setCursorPos = function(_, y) started() state.y = y end,
              write = function(text) started() state.page[state.y] = text end,
              setPageTitle = function() end,
              endPage = function() started() state.tray[#state.tray + 1] = state.page state.page = nil keep()
                harness.put('pages', #state.tray) return true end,
              getPaperLevel = function() return state.paper end,
              getInkLevel = function() return 64 end,
            }
            peripheral.getNames = function() return { 'left' } end
            peripheral.getType = function() return 'printer' end
            peripheral.wrap = function() return device end
            parallel.waitForAny(function() shell.run('printd') end, function()
              while true do
                os.pullEvent('load_paper')
                state.paper = 10
                keep()
              end
            end)
            """;

    @Test
    void printFromAnotherComputer() {
        try (var net = new NetworkWorld(new dev.trunkline.core.engine.NetLimits(), LuaWorld.exampleRom())) {
            var router = NetworkWorld.at(0, 0, 0);
            net.device(router, NodeKind.ROUTER);
            net.cable(NetworkWorld.at(1, 0, 0));
            net.cable(NetworkWorld.at(2, 0, 0));
            var server = net.computer(1, NetworkWorld.at(1, 0, 1));
            var client = net.computer(2, NetworkWorld.at(2, 0, 1));
            server.run("while not (trunkline.interfaces().eth0 or {}).address do sleep(0.2) end\n"
                    + "harness.put('address', trunkline.interfaces().eth0.address)\n" + PRINTER);
            client.run("""
                    local printing = require('trunkline.print')
                    local _, server = os.pullEvent('server')
                    local id = assert(printing.submit(server, { title = 'Note', text = 'hello\\fagain' }))
                    local job
                    repeat sleep(0.5) job = printing.job(server, id) until job and job.reason == 'out of paper'
                    harness.put('waiting', true)
                    os.pullEvent('go_on')
                    repeat sleep(0.5) job = printing.job(server, id) until job and job.state == 'done'
                    harness.put('printed', job.printed)
                    """);
            server.computer().turnOn();
            client.computer().turnOn();
            net.lua.runUntil(() -> server.value("address") != null, Duration.ofSeconds(60));
            for (var i = 0; i < 40; i++) net.lua.step();
            client.computer().queueEvent("server", new Object[] { server.value("address") });
            net.lua.runUntil(() -> client.value("waiting") != null, Duration.ofSeconds(90));
            server.computer().reboot();
            for (var i = 0; i < 40; i++) net.lua.step();
            server.computer().queueEvent("load_paper", new Object[] {});
            client.computer().queueEvent("go_on", new Object[] {});
            net.lua.runUntil(() -> client.value("printed") != null, Duration.ofSeconds(90));
            assertEquals(2, ((Number) client.value("printed")).intValue(), client.screen());
            assertEquals(2, ((Number) server.value("pages")).intValue(), server.screen());
        }
    }
}
