package dev.trunkline.testing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import dev.trunkline.luabridge.TrunklineLuaApi;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import org.junit.jupiter.api.Test;

/**
 * The server programs which left the mod, copied to /pkg as their READMEs say, on a computer which has only the
 * mod's ROM: every module loads from the install folders and every program starts far enough to print its help.
 */
class InstalledPackagesTest {
    private static final String[] PACKAGES =
            { "members", "mail", "chat", "print", "hosting", "desk", "search", "exchange", "business", "netadmin" };

    @Test
    void theyLoadFromTheirInstallFolders() throws IOException {
        var examples = Path.of(System.getProperty("trunkline.exampleRom")).resolve("examples");
        try (var world = new LuaWorld()) {
            var node = world.computer(1).addApi(new TrunklineLuaApi());
            for (var name : PACKAGES) {
                var folder = examples.resolve(name);
                try (var files = Files.walk(folder)) {
                    for (var file : files.filter(f -> f.toString().endsWith(".lua")).toList()) {
                        var to = "pkg/" + name + "/" + folder.relativize(file).toString().replace('\\', '/');
                        if (to.contains("/tests/")) continue;
                        var slash = to.lastIndexOf('/');
                        node.disk().makeDirectory(to.substring(0, slash));
                        LuaWorld.write(node.disk(), to, Files.readString(file));
                    }
                }
            }
            node.run("""
                    local folders = {}
                    for _, name in ipairs(fs.list("/pkg")) do folders[#folders + 1] = "/pkg/" .. name .. "/?.lua" end
                    package.path = table.concat(folders, ";") .. ";" .. package.path
                    for _, name in ipairs({ "accounts.members", "accounts.memberpages", "accounts.portal",
                        "accounts.setup", "mailer.server", "chatd.server", "chatd.irc", "printing.server",
                        "hosting.hostd", "hosting.tenants", "ownerdesk.desk", "ownerdesk.deskpages",
                        "ownerdesk.deskremote", "searching.searchd", "searching.index", "pbx.server", "pbx.hook",
                        "pbx.cdr", "pbx.sim", "biz.ledger", "biz.pay", "biz.site", "biz.staff" }) do
                      assert(require(name), name)
                    end
                    for _, program in ipairs({ "members/membersd", "mail/maild", "chat/ircd", "chat/irc", "print/printd",
                        "hosting/hostd", "desk/desk", "search/searchd", "exchange/pbxd", "netadmin/netadmin", "mail/mailbox" }) do
                      local out = window.create(term.current(), 1, 1, 51, 200, false)
                      local old = term.redirect(out)
                      local ran = shell.run("/pkg/" .. program .. ".lua", "--help")
                      term.redirect(old)
                      local text = ""
                      for y = 1, 200 do text = text .. out.getLine(y) end
                      assert(ran and (text:find("Usage") or text:find("usage") or text:find(program:match("[^/]+$"), 1, true)),
                        program .. ": " .. text:gsub("%s+", " "))
                    end
                    harness.put("loaded", "all")
                    """);
            world.runPrograms(Duration.ofSeconds(60));
            assertNull(node.failure());
            assertEquals("all", node.value("loaded"));
        }
    }
}
