package dev.trunkline.testing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.trunkline.luabridge.TrunklineLuaApi;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.TreeSet;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/** The Lua samples in docs/ parse, and docs/LUA_API.md lists exactly the functions which exist. */
class DocsTest {
    private static final Path DOCS = LuaWorld.modRom().resolve("../../../../../../../../docs").normalize();
    private static final String MODULES =
            "net dns registry http html web irc mail phone auth store log ui limit json image diagnose service secure trust authority confirm print printserver locker verify items";

    private static LuaNode run(LuaWorld world, String program) {
        var node = world.computer(1).addApi(new TrunklineLuaApi()).run(program);
        world.runPrograms(Duration.ofSeconds(60));
        assertNull(node.failure());
        return node;
    }

    @Test
    void luaSamplesParse() throws IOException {
        var program = new StringBuilder();
        var count = 0;
        try (var files = Files.list(DOCS)) {
            for (var file : files.filter(f -> f.toString().endsWith(".md")).sorted().toList()) {
                var block = Pattern.compile("(?ms)^```lua\\n(.*?)^```").matcher(Files.readString(file));
                while (block.find()) {
                    program.append("do local ok, err = load([====[\n").append(block.group(1))
                            .append("]====]) harness.put('sample").append(++count).append("', ok and 'ok' or '")
                            .append(file.getFileName()).append(": ' .. err) end\n");
                }
            }
        }
        assertFalse(count == 0, "no samples found");
        try (var world = new LuaWorld(LuaWorld.exampleRom())) {
            var node = run(world, program.toString());
            for (var i = 1; i <= count; i++) assertEquals("ok", node.value("sample" + i));
        }
    }

    /** The programs under "Parts of a business" run as printed, with pretend chests, phone and keyboard. */
    @Test
    void partsExamplesRun() throws IOException {
        var parts = Files.readString(DOCS.resolveSibling("examples").resolve("business/PARTS.md"));
        var block = Pattern.compile("(?ms)^```lua\\n(.*?)^```").matcher(parts);
        var program = new StringBuilder(PureLuaTest.resource("support/docparts.lua"));
        var count = 0;
        while (block.find()) {
            program.append("\nexample(").append(++count).append(", [====[\n").append(block.group(1)).append("]====])\n");
        }
        assertEquals(4, count, "counter, agree, trade, portal");
        try (var world = new LuaWorld(LuaWorld.exampleRom())) {
            var node = run(world, program.toString());
            assertEquals("Ann has 3", node.value("out1"));
            assertEquals("true,false asked", node.value("door") + " " + node.value("out2"));
            assertEquals("12", node.value("out3"));
            assertEquals("served", node.value("out4"));
        }
    }

    /** The bank and the toll bridge of docs/BUSINESS.md load and do their console and first page as printed. */
    @Test
    void businessExamplesRun() throws IOException {
        var block = Pattern.compile("(?ms)^```lua\\n(.*?)^```")
                .matcher(Files.readString(DOCS.resolve("BUSINESS.md")));
        var programs = new ArrayList<String>();
        while (block.find()) {
            if (block.group(1).startsWith("package.path")) programs.add(block.group(1));
        }
        assertEquals(2, programs.size(), "bank, toll bridge");
        var program = PureLuaTest.resource("support/docbusiness.lua")
                + "\nbusiness('bank', [====[\n" + programs.get(0) + "]====], { 'open ada', 'a long password',"
                + " 'in ada 20', 'see ada' }, function(handlers) assert(handlers['/pay'], 'no payment page') end)"
                + "\nbusiness('toll', [====[\n" + programs.get(1) + "]====], { 'no such code' }, function(handlers)\n"
                + "  local sent\n"
                + "  handlers['/']({ method = 'POST', remoteAddress = '10.0.0.9' },\n"
                + "    { write = function(_, ...) sent = table.concat({ ... }) end,\n"
                + "      redirect = function(_, url) sent = url end })\n"
                + "  harness.put('buy', sent)\nend)\n";
        try (var world = new LuaWorld(LuaWorld.exampleRom())) {
            var node = run(world, program);
            assertEquals("ok", node.value("bank.ran"));
            assertEquals("Opened.|Balance 20|20", node.value("bank.said"));
            assertEquals("ok", node.value("toll.ran"));
            assertEquals("No pass with that code.", node.value("toll.said"));
            var buy = (String) node.value("buy");
            assertTrue(buy.startsWith("https://bank.craft/pay?") && buy.contains("amount=3") && buy.contains("to=bridge"), buy);
        }
    }

    /** The samples of docs/HANDBOOK.md which need no network or blocks run as printed. */
    @Test
    void handbookSamplesRun() throws IOException {
        var block = Pattern.compile("(?ms)^```lua\\n(.*?)^```")
                .matcher(Files.readString(DOCS.resolve("HANDBOOK.md")));
        var program = new StringBuilder("local said\nlocal function run(name, source)\n"
                + "  said = {}\n"
                + "  local env = setmetatable({ print = function(...) said[#said + 1] = tostring((...)) end },"
                + " { __index = _ENV })\n"
                + "  env.require = require\n"
                + "  local ok, why = pcall(assert(load(source, '@' .. name, 't', env)))\n"
                + "  harness.put(name, ok and table.concat(said, '|') or tostring(why))\nend\n");
        var found = new TreeSet<String>();
        var wanted = java.util.Map.of("notes", "app:handler()", "ops", "trunkline.ops", "passes", "what = \"pool\"",
                "events", "trunkline.events");
        while (block.find()) {
            for (var sample : wanted.entrySet()) {
                if (!block.group(1).contains(sample.getValue())) continue;
                found.add(sample.getKey());
                program.append("run('").append(sample.getKey()).append("', [====[\n").append(block.group(1))
                        .append("]====])\n");
            }
        }
        assertEquals(wanted.keySet(), found);
        try (var world = new LuaWorld(LuaWorld.exampleRom())) {
            var node = run(world, program.toString());
            assertEquals("", node.value("notes"));
            assertEquals("handed over", node.value("ops"));
            assertEquals("true", node.value("passes"));
            assertEquals("", node.value("events"));
        }
    }

    @Test
    void documentedFunctionsMatchTheCode() throws IOException {
        var program = """
                local found = {}
                for name, value in pairs(trunkline) do
                  if type(value) == "function" then found[#found + 1] = "trunkline." .. name end
                end
                for name in pairs(trunkline.crypto) do found[#found + 1] = "trunkline.crypto." .. name end
                for name in pairs(trunkline.secure) do found[#found + 1] = "trunkline.secure." .. name end
                local moved = { members = "accounts.members", setup = "accounts.setup", portal = "accounts.portal",
                  irc = "chatd.irc", ircserver = "chatd.server", printserver = "printing.server", mailserver = "mailer.server",
                  hostd = "hosting.hostd", tenants = "hosting.tenants", desk = "ownerdesk.desk",
                  searchd = "searching.searchd", index = "searching.index", cdr = "pbx.cdr" }
                for module in ("%s"):gmatch("%%a+") do
                  for name, value in pairs(require(moved[module] or "trunkline." .. module)) do
                    if type(value) == "function" then found[#found + 1] = module .. "." .. name end
                  end
                end
                harness.put("found", table.concat(found, " "))
                """.formatted(MODULES);
        var documented = new TreeSet<String>();
        var names = "trunkline\\.crypto|trunkline\\.secure|trunkline|" + MODULES.replace(' ', '|');
        var call = Pattern.compile("(?<![\\w.:\"/])(" + names + ")\\.(\\w+)\\(")
                .matcher(Files.readString(DOCS.resolve("LUA_API.md")));
        while (call.find()) documented.add(call.group(1) + "." + call.group(2));
        try (var world = new LuaWorld(LuaWorld.exampleRom())) {
            var actual = new TreeSet<>(java.util.List.of(((String) run(world, program).value("found")).split(" ")));
            var undocumented = new ArrayList<>(actual);
            undocumented.removeAll(documented);
            var missing = new ArrayList<>(documented);
            missing.removeAll(actual);
            assertEquals("[] []", undocumented + " " + missing, "undocumented, then documented but absent");
        }
    }
}
