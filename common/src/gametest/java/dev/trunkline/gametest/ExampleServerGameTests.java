package dev.trunkline.gametest;

import static dev.trunkline.gametest.GameTests.EMPTY_STRUCTURE;

import dev.trunkline.mod.ModContent;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestSequence;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.GameType;

/**
 * Server programs of examples/ installed and started as their READMEs say, on computers behind one router, and used
 * from another: web space with search over two sites, mail between two domains, and a package which one computer
 * publishes and a turtle installs.
 */
public final class ExampleServerGameTests {
    private static final BlockPos ROUTER = new BlockPos(3, 2, 2);

    /** What every program starts with: a name, typing answers into a program, and saying how it went. */
    private static final String PRELUDE = """
            local net = require('trunkline.net')
            local registry = require('trunkline.registry')
            local http = require('trunkline.http')
            local address
            local function await(what, check, seconds)
              local deadline = os.clock() + (seconds or 90)
              while true do
                local value = check()
                if value then return value end
                if os.clock() > deadline then error('gave up: ' .. what, 0) end
                sleep(0.5)
              end
            end
            local function listening(port)
              for _, socket in ipairs(trunkline.sockets()) do
                if socket.state == 'listening' and socket.localPort == port then return true end
              end
            end
            local function own(domain)
              assert(registry.register(domain))
              assert(registry.setRecords(domain, { { n = domain, t = 'A', a = address, ttl = 60 } }))
            end
            local function install(name)
              if not fs.exists('/pkg/' .. name) then fs.copy('/rom/trunkline-test/' .. name, '/pkg/' .. name) end
            end
            local function run(...)
              assert(shell.run(...), table.concat({ ... }, ' ') .. ' failed')
            end
            -- Runs a program and answers its questions: {prompt, answer} in turn, then waits for the last text.
            local function drive(args, answers, expect)
              local old = term.current()
              local win = window.create(old, 1, 1, 51, 100, false)
              local function text()
                local lines = {}
                for y = 1, 100 do lines[#lines + 1] = (win.getLine(y):gsub('%s+$', '')) end
                return table.concat(lines, '\\n')
              end
              local function shows(needle)
                await(needle .. ' of ' .. args[1] .. ', which says ' .. text(),
                  function() return text():find(needle, 1, true) end, 60)
              end
              local ok, err
              parallel.waitForAny(
                function()
                  term.redirect(win)
                  shell.run(table.unpack(args))
                  while true do sleep(60) end
                end,
                function()
                  ok, err = pcall(function()
                    for _, each in ipairs(answers) do
                      shows(each[1])
                      if each[2] ~= '' then os.queueEvent('paste', each[2]) sleep(0.2) end
                      os.queueEvent('key', keys.enter, false)
                      sleep(0.4)
                    end
                    shows(expect)
                  end)
                end)
              term.redirect(old)
              assert(ok, err)
              return text()
            end
            local ok, problem = pcall(function()
              await('an address', function() address = net.localAddress() return address end)
              BODY
              os.setComputerLabel('done')
            end)
            if not ok then
              local file = fs.open('/why', 'w') file.write(tostring(problem)) file.close()
              os.setComputerLabel('E')
            end
            """;

    /** Computers on one cable behind a home router, with a registry node on it. */
    private static final class Town {
        final GameTestHelper helper;
        final ServerPlayer owner;
        final List<BlockPos> blocks = new ArrayList<>();

        Town(GameTestHelper helper, String player) {
            this.helper = helper;
            owner = Players.join(helper, player, new BlockPos(1, 2, 1));
            ((Players.Recorder) owner).setGameMode(GameType.SURVIVAL);
            Devices.place(helper, ROUTER, ModContent.ROUTER, owner);
            blocks.add(ROUTER);
            for (int x = 0; x <= 6; x++) {
                var cable = new BlockPos(x, 2, 3);
                helper.setBlock(cable, ModContent.COPPER_CABLE);
                blocks.add(cable);
            }
            var registry = new BlockPos(5, 2, 2);
            helper.setBlock(registry, ModContent.REGISTRY_NODE);
            blocks.add(registry);
        }

        /** The computer of a slot, 0 to 3; an advanced one, so that services run in a tab. */
        Computer boot(int slot, String body) {
            return boot(slot, "computer_advanced", body);
        }

        Computer boot(int slot, String block, String body) {
            var at = new BlockPos(2 * slot, 2, 5);
            Devices.place(helper, at.north(), ModContent.NETWORK_INTERFACE, owner);
            var id = TestComputers.boot(helper, at, block, PRELUDE.replace("BODY", body));
            blocks.add(at);
            blocks.add(at.north());
            return new Computer(at, id);
        }

        void done(Computer computer, String name) {
            var label = TestComputers.label(helper, computer.at);
            if (label.equals("E")) {
                throw new AssertionError(name + ": " + TestComputers.read(helper, computer.id, "why"));
            }
            helper.assertTrue(label.equals("done"), name + " is not ready");
        }

        void clear() {
            ((Players.Recorder) owner).leave();
            for (var block : blocks.reversed()) Network.clear(helper, block);
        }
    }

    private record Computer(BlockPos at, int id) {
    }

    private static final String HOST = """
              own('host.craft')
              install('members')
              install('hosting')
              drive({ '/pkg/hosting/hostd.lua', 'init' },
                { { 'Your domain', 'host.craft' }, { 'Let anyone sign up', '' }, { 'Point *.host.craft here', '' } },
                'Padlock made.')
              run('service', 'enable', 'hostd', '/pkg/hosting/hostd.lua')
              await('hostd', function() return listening(443) end)
            """;

    private static final String SHOP = """
              own('shop.craft')
              local file = fs.open('/www/index.html', 'w')
              file.write('<title>Shop</title><h1>Apples and nails</h1><p>We sell galoshes too.</p>')
              file.close()
              run('webd', 'init')
              run('service', 'enable', 'webd')
              await('webd', function() return listening(80) end)
            """;

    /** A customer of the host: an account, a page sent from here, and the page read back under its own name. */
    private static final String CUSTOMER = """
              local reply = assert(http.request({ url = 'https://www.host.craft/signup', method = 'POST',
                body = 'name=bob&password=bob-secret', redirects = 0,
                headers = { ['Content-Type'] = 'application/x-www-form-urlencoded' } }))
              assert(reply.status < 400, 'signup ' .. reply.status)
              local file = fs.open('/index.html', 'w')
              file.write('<title>Bob</title><h1>Bob grows galoshes</h1>')
              file.close()
              install('hosting')
              drive({ '/pkg/hosting/hostd.lua', 'put', 'host.craft', '/index.html' },
                { { 'Account', 'bob' }, { 'Password:', 'bob-secret' } }, 'Done.')
              local page = assert(http.get('https://bob.host.craft/'))
              assert(page.body:find('Bob grows galoshes', 1, true), page.body)
            """;

    private static final String SEARCH = """
              own('find.craft')
              install('search')
              drive({ '/pkg/search/searchd.lua', 'init' },
                { { 'Its name (domain)', 'find.craft' }, { 'Title', '' }, { 'Let anyone add sites', '' },
                  { 'Sites to read', 'shop.craft bob.host.craft' } }, 'Keep it on')
              run('cert', 'find.craft')
              run('service', 'enable', 'searchd', '/pkg/search/searchd.lua')
              await('searchd', function() return listening(443) end)
              -- Somebody who looks for a word which is on both sites.
              local seen
              await('both sites in the search', function()
                local page = http.get('https://find.craft/search?q=galoshes')
                seen = page and page.body or seen
                return page and page.body:find('bob.host.craft', 1, true) and page.body:find('shop.craft', 1, true)
              end, 180)
            """;

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 10 * LuaPacing.TIMEOUT_TICKS, batch = "web_examples")
    public void webSpaceAndSearchOverTwoSites(GameTestHelper helper) {
        var town = new Town(helper, "web-owner");
        var host = town.boot(0, HOST);
        var shop = town.boot(1, SHOP);
        var later = new Computer[2];
        GameTestSequence sequence = helper.startSequence();
        sequence.thenWaitUntil(LuaPacing.paced(() -> {
                    town.done(host, "host");
                    town.done(shop, "shop");
                }))
                .thenExecute(() -> later[0] = town.boot(2, CUSTOMER))
                .thenWaitUntil(LuaPacing.paced(() -> town.done(later[0], "customer")))
                .thenExecute(() -> later[1] = town.boot(3, SEARCH))
                .thenWaitUntil(LuaPacing.paced(() -> town.done(later[1], "search")))
                .thenExecute(town::clear)
                .thenSucceed();
    }

    private static String mailServer(String domain, String user) {
        return """
                  assert(registry.register('DOMAIN'))
                  assert(registry.setRecords('DOMAIN', { { n = 'DOMAIN', t = 'A', a = address, ttl = 60 },
                    { n = 'DOMAIN', t = 'MX', p = 10, d = 'DOMAIN', ttl = 60 } }))
                  install('members')
                  install('mail')
                  run('/pkg/mail/maild.lua', 'init', 'DOMAIN')
                  run('/pkg/mail/maild.lua', 'adduser', 'USER@DOMAIN', 'USER-secret')
                  run('service', 'enable', 'maild', '/pkg/mail/maild.lua')
                  await('maild', function() return listening(25) end)
                """.replace("DOMAIN", domain).replace("USER", user);
    }

    /** Alice writes from her domain to Bob at his; both read with their own passwords. */
    private static final String WRITER = """
              local mail = require('trunkline.mail')
              local function box(who, password)
                local session = assert(mail.open(who))
                assert(session:login(password))
                return session
              end
              local alice = box('alice@a.craft', 'alice-secret')
              assert(alice:submit({ to = 'bob@b.craft', subject = 'Galoshes', body = 'Two pairs, please.' }))
              local bob = box('bob@b.craft', 'bob-secret')
              local got = await('the letter at b.craft', function()
                local list = assert(bob:list('inbox'))
                return list.messages[1]
              end)
              local message = assert(bob:fetch('inbox', got.uid))
              assert(message.from == 'alice@a.craft', message.from)
              assert(message.body == 'Two pairs, please.', message.body)
              assert(bob:submit({ to = message.from, subject = 'Re: Galoshes', body = 'On the way.' }))
              await('the answer at a.craft', function()
                local first = assert(alice:list('inbox')).messages[1]
                return first and first.from == 'bob@b.craft'
              end)
            """;

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 10 * LuaPacing.TIMEOUT_TICKS, batch = "mail_examples")
    public void mailBetweenTwoDomains(GameTestHelper helper) {
        var town = new Town(helper, "mail-owner");
        var first = town.boot(0, mailServer("a.craft", "alice"));
        var second = town.boot(1, mailServer("b.craft", "bob"));
        var writer = new Computer[1];
        helper.startSequence()
                .thenWaitUntil(LuaPacing.paced(() -> {
                    town.done(first, "a.craft");
                    town.done(second, "b.craft");
                }))
                .thenExecute(() -> writer[0] = town.boot(2, WRITER))
                .thenWaitUntil(LuaPacing.paced(() -> town.done(writer[0], "writer")))
                .thenExecute(town::clear)
                .thenSucceed();
    }

    /** A program published from a computer's own website, as 'help pkg' says. */
    private static final String PUBLISHER = """
              own('pkg.craft')
              run('webd', 'init')
              run('cert', 'pkg.craft')
              local store = require('trunkline.store')
              local config = store.readTable('/etc/webd.cfg')
              config.default.secure = true
              assert(store.writeTable('/etc/webd.cfg', config))
              run('service', 'enable', 'webd')
              await('webd', function() return listening(443) end)
              local file = fs.open('/hello.lua', 'w')
              file.write('local file = fs.open("/greeted", "w") file.write("yes") file.close() print("Hello")')
              file.close()
              drive({ 'pkg', 'publish', '/hello.lua' },
                { { 'Version', '' }, { 'Short title', '' }, { 'One line about it', '' }, { 'Author', 'tess' } },
                'pkg install pkg.craft/hello')
            """;

    private static final String INSTALLER = """
              assert(turtle, 'this is the turtle')
              drive({ 'pkg', 'install', 'pkg.craft/hello' }, { { 'Install (y/N)', 'y' } }, 'Installed hello')
              run('hello')
              assert(fs.exists('/greeted'), 'the program did not run')
              drive({ 'pkg', 'remove', 'hello' }, {}, 'emoved')
              assert(not fs.exists('/pkg/bin/hello.lua'), 'still there')
            """;

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 10 * LuaPacing.TIMEOUT_TICKS, batch = "package_examples")
    public void aPackageIsPublishedAndInstalledByATurtle(GameTestHelper helper) {
        var town = new Town(helper, "package-owner");
        var publisher = town.boot(0, PUBLISHER);
        var installer = new Computer[1];
        helper.startSequence()
                .thenWaitUntil(LuaPacing.paced(() -> town.done(publisher, "publisher")))
                .thenExecute(() -> installer[0] = town.boot(1, "turtle_normal", INSTALLER))
                .thenWaitUntil(LuaPacing.paced(() -> town.done(installer[0], "installer")))
                .thenExecute(town::clear)
                .thenSucceed();
    }

    /** The owner's desk set up as 'desk init' guides, served by webd. */
    private static final String DESK = """
              own('desk.craft')
              install('members')
              install('desk')
              drive({ '/pkg/desk/desk.lua', 'init', 'desk.craft' },
                { { 'Desk username', '' }, { 'New password', 'desk-secret' }, { 'Again', 'desk-secret' },
                  { 'Manage from other computers', '' } }, 'service restart webd')
              run('service', 'enable', 'webd')
              await('webd', function() return listening(443) end)
            """;

    /** The owner, from another computer: the sign-in page, the password, and the desk behind it. */
    private static final String OWNER = """
              local jar = http.cookieJar()
              local function ask(url, body)
                return assert(http.request({ url = url, method = body and 'POST' or 'GET', body = body, jar = jar,
                  headers = body and { ['Content-Type'] = 'application/x-www-form-urlencoded' } or nil }))
              end
              local page = ask('https://desk.craft/desk')
              local token = assert(page.body:match('name="_token" value="([^"]+)"'), page.body)
              local inside = ask('https://desk.craft/desk/signin', http.buildQuery({ { '_token', token },
                { 'name', 'owner' }, { 'password', 'wrong' } }))
              assert(inside.body:find('For owners and staff', 1, true), 'a wrong password opened the desk')
              token = assert(inside.body:match('name="_token" value="([^"]+)"'), inside.body)
              inside = ask('https://desk.craft/desk/signin', http.buildQuery({ { '_token', token },
                { 'name', 'owner' }, { 'password', 'desk-secret' } }))
              assert(not inside.body:find('For owners and staff', 1, true), inside.body)
              assert(inside.body:find('Activity', 1, true), inside.body)
            """;

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 10 * LuaPacing.TIMEOUT_TICKS, batch = "desk_example")
    public void theOwnersDeskIsUsedFromAnotherComputer(GameTestHelper helper) {
        var town = new Town(helper, "desk-owner");
        var desk = town.boot(0, DESK);
        var owner = new Computer[1];
        helper.startSequence()
                .thenWaitUntil(LuaPacing.paced(() -> town.done(desk, "desk")))
                .thenExecute(() -> owner[0] = town.boot(1, OWNER))
                .thenWaitUntil(LuaPacing.paced(() -> town.done(owner[0], "owner")))
                .thenExecute(town::clear)
                .thenSucceed();
    }
}
