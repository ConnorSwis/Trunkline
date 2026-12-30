package dev.trunkline.shots;

import com.mojang.authlib.GameProfile;
import dev.trunkline.client.phone.CellScreen;
import dev.trunkline.client.phone.DeskPhoneScreen;
import dev.trunkline.client.phone.PhoneClient;
import dev.trunkline.client.phone.PhoneShell;
import dev.trunkline.mod.ModContent;
import dev.trunkline.mod.block.DeviceBlockEntity;
import dev.trunkline.mod.block.NetworkBlock;
import dev.trunkline.mod.cell.CellService;
import dev.trunkline.mod.cell.CellphoneItem;
import dev.trunkline.mod.gui.phone.PhoneScreens;
import dev.trunkline.mod.net.NetworkService;
import dev.trunkline.mod.net.Positions;
import io.netty.channel.embedded.EmbeddedChannel;
import java.io.File;
import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.world.Difficulty;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Development tool, never shipped. With {@code -Dtrunkline.cell=DIR} it clicks and types through the cellphone and
 * desk phone screens in a real client (hidden window), against the shipped exchange and web server running on a
 * computer in the world and a second player with a phone, checks the effects on the server, takes screenshots at
 * several sizes and writes {@code results.txt}.
 */
public class CellTests {
    private static final Logger LOG = LoggerFactory.getLogger("trunkline-cell");
    static final String[][] SIZES = { { "320x240", "1280", "960", "4" }, { "720p-scale2", "1280", "720", "2" },
            { "720p-scale3", "1280", "720", "3" } };
    private static final String KEY = "sesame-street";

    /** A very small https server for one certificate: enough for the phone, until webd serves https. */
    private static final String SERVE = """
              local function serve(conn, certificate, route)
                if not secure.wrapServer(conn, certificate) then return end
                local method, path = (conn:readLine(10) or ''):match('^(%u+) (%S+)')
                if not method then return end
                local length = 0
                while true do
                  local header = conn:readLine(10)
                  if not header or header == '' then break end
                  length = tonumber(header:lower():match('^content%-length: *(%d+)')) or length
                end
                local request = { method = method, path = path, remoteAddress = conn.remoteAddress, secure = true,
                  body = length > 0 and conn:readExactly(length, 10) or '' }
                local response = { status = 200, headers = {}, body = '' }
                function response:setHeader(name, value) self.headers[name] = value end
                function response:send(text) self.body = text end
                route(request, response)
                local head = 'HTTP/1.1 ' .. response.status .. ' X\\r\\nConnection: close\\r\\nContent-Length: '
                  .. #response.body .. '\\r\\n'
                for name, value in pairs(response.headers) do head = head .. name .. ': ' .. value .. '\\r\\n' end
                conn:send(head .. '\\r\\n' .. response.body, 10)
                conn:finish(5)
              end
            """;

    /** An authority on a computer of its own: it vouches for the bank and has revoked nothing. */
    private static final String AUTHORITY = """
            local ok, problem = pcall(function()
              local net = require('trunkline.net')
              local json = require('trunkline.json')
              local secure = require('trunkline.secure')
              local registry = require('trunkline.registry')
              local address
              repeat
                sleep(0.5)
                address = net.localAddress()
              until address
              assert(registry.register('ca.craft'))
              assert(registry.setRecords('ca.craft', { { n = 'ca.craft', t = 'A', a = address, ttl = 60 } }))
              local certificate = assert(secure.newCert('ca.craft'))
            """ + SERVE + """
              local scheduler = net.scheduler(function(err) os.setComputerLabel('E ' .. tostring(err)) end)
              assert(net.serve(443, function(conn)
                serve(conn, certificate, function(request, response)
                  response.body = '[]'
                  if request.path == '/.well-known/trunkline-app.json' then
                    response.headers['Content-Type'] = 'application/json'
                    response.body = json.encode({ manifest = 1, name = 'Town Notes', version = '1', start = '/',
                      permissions = json.array({}) })
                  end
                end)
              end, { scheduler = scheduler }))
              assert(net.serve(80, function(conn)
                local key = assert(secure.ownerKey('bank.craft', { fresh = true }))
                local token = assert(secure.sign(certificate, 'endorse', { domain = 'bank.craft', name = 'Town Bank',
                  pub = trunkline.crypto.toHex(key) }, 80 * 86400))
                conn:send(token .. '\\n', 10)
                conn:finish(5)
              end, { scheduler = scheduler }))
              os.setComputerLabel('ca ready')
              scheduler:run()
            end)
            if not ok then os.setComputerLabel('E ' .. tostring(problem)) end
            """;

    /** The bank, beside the town's web server: a set-up page, a page of its own and its endorsement. */
    private static final String BANK = """
              local net = require('trunkline.net')
              local json = require('trunkline.json')
              local secure = require('trunkline.secure')
              local registry = require('trunkline.registry')
              assert(registry.register('bank.craft'))
              assert(registry.setRecords('bank.craft', { { n = 'bank.craft', t = 'A', a = address, ttl = 60 } }))
              local certificate = assert(secure.newCert('bank.craft'))
            """ + SERVE + """
              local texts = {
                [('0'):rep(31) .. '1'] = 'Pay 25 to shop.craft',
                [('0'):rep(31) .. '2'] = 'Order 1187 from the harbour warehouse\\nOak planks: 64\\nDried kelp: 12 barrels\\n'
                  .. 'Glass panes: 128\\nLanterns: 16\\nDelivery to the north gate on the second day\\n'
                  .. 'The goods stay with the warehouse until they are paid for in full.\\n'
                  .. 'A broken or missing crate is replaced once, if told within three days of delivery.\\n'
                  .. 'Averyveryveryveryveryveryveryveryverylongwordwhichmustwrap\\nTotal: 410 emeralds',
                [('0'):rep(31) .. '3'] = 'Sign in from a new computer',
              }
              local function app(request, response)
                local function page(title, html)
                  response.headers['Content-Type'] = 'text/html'
                  response.body = '<title>' .. title .. '</title>' .. html
                  return true
                end
                local function object(value)
                  response.headers['Content-Type'] = 'application/json'
                  response.body = json.encode(value)
                  return true
                end
                if request.path == '/.well-known/trunkline-app.json' then
                  return object({ manifest = 1, name = 'The Bank', version = '1', start = '/app',
                    permissions = json.array({}) })
                end
                local id = request.path:match('^/%.trunkline/confirm/(%x+)$')
                if id then
                  if request.method == 'GET' and texts[id] then
                    return object({ ok = true, v = 1, id = id, text = texts[id],
                      expires = os.epoch('utc') + 300000 })
                  end
                  return object({ ok = request.method == 'POST' })
                end
                if request.path == '/app' then
                  return page('The Bank', '<h1>Town Bank</h1><p>Balance: 240 emeralds</p>'
                    .. '<p><a href="tel:5550123">Call the counter</a></p>'
                    .. '<p><a href="sms:5550123?body=Please%20hold%20my%20order%201187%20until%20Friday.">Text the counter</a></p>'
                    .. '<p><a href="mailto:counter@town.craft?subject=Order%201187&body=Hello%2C%20I%20would%20like%20to%20change%20the%20delivery%20day.">Write to us</a></p>'
                    .. '<p><a href="trunkline:contact?number=5550123&name=Town%20Bank%20counter">Save our number</a></p>'
                    .. '<p><a href="trunkline:confirm?id=' .. ('0'):rep(31) .. '1">Pay</a> '
                    .. '<a href="trunkline:confirm?id=' .. ('0'):rep(31) .. '2">Order</a> '
                    .. '<a href="trunkline:confirm?id=' .. ('0'):rep(31) .. '3">Sign in</a></p>')
                end
                if request.path == '/note' then
                  if request.method == 'GET' then visits = (visits or 0) + 1 end
                  return page('Note', '<h1>Note</h1>' .. (request.method == 'POST' and '<p>Pinned.</p>' or '')
                    .. '<p>Visit ' .. visits .. '</p><form method="post" action="/note">'
                    .. '<input name="text"> <input type="submit" value="Pin it"></form>'
                    .. '<p><a href="trunkline:install?app=town.craft">Get the town app</a></p>')
                end
                if request.path == '/store' then
                  return page('Town Store', '<h1>Town Store</h1><p>Apps of the town.</p>'
                    .. '<p><a href="trunkline:install?app=ca.craft">Get Town Notes</a></p>')
                end
                return false
              end
              local function route(request, response)
                if app(request, response) then return end
                if request.path == '/account' then
                  local asked = json.decode(request.body, 512)
                  response.headers['Content-Type'] = 'application/json'
                  response.body = json.encode({ ok = true, domain = 'bank.craft', name = 'alex',
                    mail = asked.op == 'look' and 'alex@bank.craft' or nil, number = asked.op == 'look' and '601' or nil })
                  return
                end
                if request.path == '/setup' then
                  response.headers['Content-Type'] = 'text/html'
                  response.body = '<title>Your account</title><h1>Your account</h1>'
                    .. '<p><a href="trunkline:join?code=ABCDEFGHJKLM">Set up this phone</a></p>'
                  return
                end
                if request.path == '/.well-known/trunkline-endorsements' then
                  local conn = assert(net.connect('ca.craft', 80, 10))
                  local token = assert(conn:readLine(10, 8192))
                  conn:close()
                  response.body = json.encode(json.array({ token }))
                  return
                end
                response.headers['Content-Type'] = 'text/html'
                response.body = '<title>The Bank</title><h1>Town Bank</h1><p>Your savings are safe here.</p>'
              end
              local scheduler = net.scheduler(function(err) print('bank: ' .. tostring(err)) end)
              assert(net.serve(443, function(conn) serve(conn, certificate, route) end,
                { scheduler = scheduler, maxClients = 8 }))
              local function run() scheduler:run() end
            """;

    private static final String SERVER = """
            local ok, problem = pcall(function()
              local address
              repeat
                sleep(0.5)
                local eth = trunkline.interfaces().eth0
                address = eth and eth.address
              until address
              local function write(path, text)
                local file = fs.open(path, "w")
                file.write(text)
                file.close()
              end
              write("/www/index.html", [[<html><head><title>Town news</title></head><body>
            <h1>Town news</h1>
            <img src="/flag.nfp" alt="The town flag">
            <p>Welcome to the town board. Read about the <a href="/mine.html">new mine</a> or leave a greeting.</p>
            <ul><li>Market on Saturday</li><li>Bridge repaired</li></ul>
            <p><a href="/hello">Sign the guest book</a></p>
            </body></html>]])
              write("/www/mine.html", "<title>The mine</title><h1>The new mine</h1><p>It is open. Bring torches.</p><p><a href='/'>Back to the news</a></p>")
              write("/www/flag.nfp", "bbbbbbbbbbbbbbbbbbbbbbbb\\nbbbbbb4444bbbbbbbbbbbbbb\\nbbbbb444444bbbbbbbbbbbbb\\nbbbbbb4444bbbbbbbbbbbbbb\\nbbbbbbbbbbbbbbbbbbbbbbbb\\ndddddddddddddddddddddddd\\ndddddddddddddddddddddddd\\n")
              -- The exchange is a player program, not part of the jar: installed as its README says.
              if not fs.exists("/pkg/exchange") then fs.copy("/rom/trunkline-test/exchange", "/pkg/exchange") end
              shell.setAlias("pbxd", "/pkg/exchange/pbxd.lua")
              shell.run("webd", "init")
              shell.run("pbxd", "init", "--signup", "on")
              shell.run("domain", "register", "town.craft")
              shell.run("domain", "set", "town.craft", "mail", "A", address)
              shell.run("domain", "set", "town.craft", "@", "MX", "mail")
              shell.run("maild", "init", "town.craft")
              shell.run("maild", "adduser", "alex@town.craft", "alex-pass")
              shell.run("maild", "adduser", "bob@town.craft", "bob-pass")
              assert(require("trunkline.dns").mx("town.craft"), "the mail domain was not set up")
            """ + BANK + """
              os.setComputerLabel("ready " .. address)
              -- Kept in a window, so that a daemon which ends can be quoted.
              local seen = window.create(term.current(), 1, 1, 51, 19)
              term.redirect(seen)
              local which = parallel.waitForAny(function() shell.run("pbxd") end, function() shell.run("webd") end,
                function()
                  -- The mail server is a package; without it the rest still runs.
                  if shell.resolveProgram("maild") then shell.run("maild") else while true do sleep(60) end end
                end, run)
              local said = ""
              for y = 1, 19 do
                local line = seen.getLine(y):gsub("%s+$", "")
                if line ~= "" then said = said .. " | " .. line end
              end
              error("stopped: " .. which .. said)
            end)
            if not ok then os.setComputerLabel("E " .. tostring(problem)) end
            """;

    record Step(int delay, int limit, BooleanSupplier ready, Runnable action, String what) {
    }

    final ArrayDeque<Step> steps = new ArrayDeque<>();
    final List<String> results = new ArrayList<>();
    File directory;
    int waited;
    boolean started;
    int checks;
    int failures;
    int lastImage;

    BlockPos base;
    BlockPos accessPoint;
    BlockPos computer;
    BlockPos authority;
    BlockPos desk;
    String server;
    ServerPlayer bob;
    UUID mine;
    UUID theirs;

    void install() {
        var target = System.getProperty("trunkline.cell");
        if (target == null) return;
        directory = new File(target);
        directory.mkdirs();
        Harness.onTick(this::tick);
    }

    static Minecraft mc() {
        return Minecraft.getInstance();
    }

    void tick(Minecraft client) {
        if (!started) {
            if (!(client.screen instanceof TitleScreen) || client.getOverlay() != null) return;
            started = true;
            GLFW.glfwHideWindow(client.getWindow().getWindow());
            createWorld(client);
            script();
            return;
        }
        client.setWindowActive(true);
        if (client.player == null || client.level == null || client.getSingleplayerServer() == null) return;
        var step = steps.peek();
        if (step == null || ++waited < step.delay) return;
        if (!step.ready.getAsBoolean()) {
            if (waited > step.limit) {
                check(false, "never ready: " + step.what + " " + describe());
                shot("failure-" + checks);
                steps.poll();
                waited = 0;
            }
            return;
        }
        steps.poll();
        waited = 0;
        try {
            step.action.run();
        } catch (RuntimeException e) {
            LOG.error("Step failed: {}", step.what, e);
            check(false, step.what + ": " + e);
        }
    }

    String describe() {
        if (mc().screen instanceof CellScreen s) return "[page " + s.pageName() + ", toast " + s.toastText() + "]";
        if (mc().screen instanceof DeskPhoneScreen s) return "[desk " + s.pageName() + ", toast " + s.toastText() + "]";
        return "[screen " + (mc().screen == null ? "none" : mc().screen.getClass().getSimpleName()) + "]";
    }

    void createWorld(Minecraft client) {
        client.options.pauseOnLostFocus = false;
        client.getTutorial().setStep(net.minecraft.client.tutorial.TutorialSteps.NONE);
        var settings = new LevelSettings("trunkline-cell-" + System.currentTimeMillis(), GameType.CREATIVE, false,
                Difficulty.PEACEFUL, false, new GameRules(), WorldDataConfiguration.DEFAULT);
        client.createWorldOpenFlows().createFreshLevel(settings.levelName(), settings,
                new WorldOptions(1L, false, false), registries -> registries.registryOrThrow(Registries.WORLD_PRESET)
                        .getHolderOrThrow(WorldPresets.FLAT).value().createWorldDimensions(),
                client.screen);
    }

    // ---- steps ----

    void then(int delay, String what, Runnable action) {
        steps.add(new Step(delay, 100, () -> true, action, what));
    }

    void await(String what, int limit, BooleanSupplier condition) {
        steps.add(new Step(2, limit, () -> safe(condition), () -> {
        }, what));
    }

    void await(String what, BooleanSupplier condition) {
        await(what, 400, condition);
    }

    static <T> T onServer(Supplier<T> action) {
        return mc().getSingleplayerServer().submit(action).join();
    }

    void server(Consumer<ServerPlayer> action) {
        var id = mc().player.getUUID();
        onServer(() -> {
            action.accept(mc().getSingleplayerServer().getPlayerList().getPlayer(id));
            return null;
        });
    }

    void onPlayer(int delay, String what, Consumer<ServerPlayer> action) {
        then(delay, what, () -> server(action));
    }

    void check(boolean ok, String what) {
        checks++;
        if (!ok) failures++;
        results.add((ok ? "PASS " : "FAIL ") + what);
        LOG.info("{} {}", ok ? "PASS" : "FAIL", what);
    }

    /** A check which is given a moment to become true. */
    void expect(String what, BooleanSupplier condition) {
        steps.add(new Step(2, 1000, () -> waited > 300 || safe(condition), () -> {
            boolean ok = safe(condition);
            check(ok, ok ? what : what + " " + describe());
            if (!ok) shot("failure-" + checks);
        }, what));
    }

    static boolean safe(BooleanSupplier condition) {
        try {
            return condition.getAsBoolean();
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** The server's own player, for a call which is already on the server thread. */
    ServerPlayer asMePlayer() {
        return mc().getSingleplayerServer().getPlayerList().getPlayer(mc().player.getUUID());
    }

    static CellService cells() {
        return CellService.current();
    }

    <T> T asMe(java.util.function.BiFunction<CellService, ServerPlayer, T> what) {
        var id = mc().player.getUUID();
        return onServer(() -> what.apply(cells(), mc().getSingleplayerServer().getPlayerList().getPlayer(id)));
    }

    dev.trunkline.mod.cell.CellState state() {
        return asMe((s, p) -> s.state(p, mine));
    }

    dev.trunkline.mod.cell.CellState bobState() {
        return onServer(() -> cells().state(bob, theirs));
    }

    // ---- input ----

    static void call(Object target, String name, Class<?>[] types, Object... args) {
        try {
            Method method = target.getClass().getDeclaredMethod(name, types);
            method.setAccessible(true);
            method.invoke(target, args);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    static void point(double x, double y) {
        var window = mc().getWindow();
        // A phone screen is drawn enlarged: its components are placed in the smaller space.
        if (mc().screen instanceof PhoneShell phone) {
            x *= phone.zoom();
            y *= phone.zoom();
        }
        call(mc().mouseHandler, "onMove", new Class<?>[] { long.class, double.class, double.class },
                window.getWindow(), x * window.getScreenWidth() / window.getGuiScaledWidth(),
                y * window.getScreenHeight() / window.getGuiScaledHeight());
    }

    static void mouse(int action) {
        call(mc().mouseHandler, "onPress", new Class<?>[] { long.class, int.class, int.class, int.class },
                mc().getWindow().getWindow(), 0, action, 0);
    }

    static void key(int key) {
        for (int action : new int[] { GLFW.GLFW_PRESS, GLFW.GLFW_RELEASE }) {
            mc().keyboardHandler.keyPress(mc().getWindow().getWindow(), key, GLFW.glfwGetKeyScancode(key), action, 0);
        }
    }

    static io.wispforest.owo.ui.core.Component find(String id) {
        return mc().screen instanceof PhoneShell screen ? screen.find(id) : null;
    }

    void click(String id, double across, double down) {
        await(id, 200, () -> find(id) != null);
        then(2, "scroll to " + id, () -> {
            var target = find(id);
            if (target == null) return;
            for (var parent = target.parent(); parent != null; parent = parent.parent()) {
                if (parent instanceof io.wispforest.owo.ui.container.ScrollContainer<?> area) {
                    if (target.y() < area.y() || target.y() + target.height() > area.y() + area.height()) {
                        area.scrollTo(target);
                    }
                    break;
                }
            }
        });
        then(8, "click " + id, () -> {
            var target = find(id);
            if (target == null) {
                check(false, "not on screen: " + id + " " + describe());
                return;
            }
            point(target.x() + target.width() * across, target.y() + target.height() * down);
            mouse(GLFW.GLFW_PRESS);
            mouse(GLFW.GLFW_RELEASE);
        });
    }

    void click(String id) {
        click(id, 0.5, 0.5);
    }

    void press(int key) {
        then(3, "key " + key, () -> key(key));
    }

    void type(String text) {
        then(3, "type " + text, () -> text.codePoints().forEach(c -> call(mc().keyboardHandler, "charTyped",
                new Class<?>[] { long.class, int.class, int.class }, mc().getWindow().getWindow(), c, 0)));
    }

    void write(String id, String text) {
        if (id.startsWith("pin")) {
            // A PIN pad has no box to click into: the keyboard's digits go to whichever pad is on screen.
            await(id, 200, () -> find(id) != null);
            then(2, "erase the PIN", () -> {
                for (int i = 0; i < 8; i++) key(GLFW.GLFW_KEY_BACKSPACE);
            });
            type(text);
            return;
        }
        click(id);
        press(GLFW.GLFW_KEY_END);
        then(2, "erase", () -> {
            for (int i = 0; i < 80; i++) key(GLFW.GLFW_KEY_BACKSPACE);
        });
        type(text);
    }

    String box(String id) {
        return find(id + "-box") instanceof io.wispforest.owo.ui.component.TextBoxComponent box ? box.getValue() : null;
    }

    void page(String name) {
        await("page " + name, () -> mc().screen instanceof CellScreen s && s.pageName().equals(name)
                || mc().screen instanceof DeskPhoneScreen d && d.pageName().equals(name));
    }

    // ---- pictures ----

    void shot(String name) {
        try (var image = Screenshot.takeScreenshot(mc().getMainRenderTarget())) {
            var file = new File(directory, name + ".png");
            image.writeToFile(file);
            int hash = java.util.Arrays.hashCode(Files.readAllBytes(file.toPath()));
            if (hash == lastImage) check(false, "screenshot " + name + " is identical to the one before");
            lastImage = hash;
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    void picture(String name) {
        then(2, "pointer away", () -> point(2, 2));
        then(12, "shot " + name, () -> shot(name));
    }

    void resize(String[] size) {
        then(2, "size " + size[0], () -> {
            var window = mc().getWindow();
            mc().options.guiScale().set(Integer.parseInt(size[3]));
            // The sizes are in screen pixels; a high-density display has several of them to a window unit.
            double density = (double) window.getWidth() / window.getScreenWidth();
            window.setWindowed((int) Math.round(Integer.parseInt(size[1]) / density),
                    (int) Math.round(Integer.parseInt(size[2]) / density));
            mc().resizeDisplay();
        });
        then(30, "settle", () -> {
        });
    }

    /** The page on screen at every size, then back to the first. */
    void everySize(String name) {
        for (var size : SIZES) {
            resize(size);
            picture(name + "-" + size[0]);
        }
        resize(SIZES[2]);
    }

    // ---- the world ----

    void place(ServerPlayer player, BlockPos pos, Block block) {
        var level = player.serverLevel();
        level.setBlockAndUpdate(pos, block.defaultBlockState());
        if (level.getBlockEntity(pos) instanceof DeviceBlockEntity entity) {
            entity.setOwner(player.getUUID());
            NetworkService.current().blockPlaced(level, pos, (NetworkBlock) block, player.getUUID());
        }
    }

    static void stand(ServerPlayer player, BlockPos pos, BlockPos lookAt) {
        double dx = lookAt.getX() - pos.getX(), dz = lookAt.getZ() - pos.getZ();
        float yaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
        player.teleportTo(player.serverLevel(), pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5, yaw, 20);
    }

    void build(ServerPlayer player) {
        base = player.blockPosition();
        for (var rule : List.of("doDaylightCycle false", "doWeatherCycle false", "doMobSpawning false")) {
            player.server.getCommands().performPrefixedCommand(player.server.createCommandSourceStack(),
                    "gamerule " + rule);
        }
        player.server.getCommands().performPrefixedCommand(player.server.createCommandSourceStack(), "time set 3000");
        var router = base.offset(0, 0, 4);
        place(player, router, ModContent.ROUTER);
        accessPoint = router.offset(-1, 0, 0);
        place(player, accessPoint, ModContent.ACCESS_POINT);
        place(player, router.offset(1, 0, 0), ModContent.COPPER_CABLE);
        place(player, router.offset(1, 1, 0), ModContent.REGISTRY_NODE);
        place(player, router.offset(2, 0, 0), ModContent.NETWORK_INTERFACE);
        computer = router.offset(3, 0, 0);
        place(player, router.offset(0, 0, -1), ModContent.COPPER_CABLE);
        desk = router.offset(0, 0, -2);
        place(player, desk, ModContent.PHONE);

        place(player, router.offset(0, 0, 1), ModContent.COPPER_CABLE);
        place(player, router.offset(0, 0, 2), ModContent.REGISTRY_NODE);
        place(player, router.offset(1, 0, 1), ModContent.NETWORK_INTERFACE);
        authority = router.offset(1, 0, 2);
        // Only an exchange with a domain and a certificate can show a caller as verified.
        var only = System.getProperty("trunkline.cell.only");
        if (only == null || !only.contains("apps4")) startComputer(player, computer, only == null || !only.contains("caller") ? SERVER
                : SERVER.replace("shell.run(\"pbxd\", \"init\", \"--signup\", \"on\")", "")
                        .replace("shell.run(\"domain\", \"register\", \"town.craft\")", """
                                shell.run("domain", "register", "town.craft")
                                shell.run("pbxd", "init", "town.craft", "--signup", "on", "--cert", "on")"""));
        boolean apps = only != null && only.contains("apps4");
        if (apps) {
            startComputer(player, computer, appSite("dial.craft", "dialler",
                    "{\"manifest\":1,\"name\":\"Dialler\",\"permissions\":[\"calls\",\"contacts\"]}"));
        }
        startComputer(player, authority, apps ? appSite("tools.craft", "messages",
                "{\"manifest\":1,\"name\":\"Messages\",\"permissions\":[\"texts\",\"contacts\"]}") : AUTHORITY);
    }

    static void startComputer(ServerPlayer player, BlockPos pos, String program) {
        var level = player.serverLevel();
        int id = dan200.computercraft.api.ComputerCraftAPI.createUniqueNumberedSaveDir(player.server, "computer");
        var mount = dan200.computercraft.api.ComputerCraftAPI.createSaveDirMount(player.server, "computer/" + id,
                1_000_000);
        try (var out = mount.openFile("startup.lua", dan200.computercraft.api.filesystem.MountConstants.WRITE_OPTIONS)) {
            out.write(java.nio.ByteBuffer.wrap(program.getBytes(StandardCharsets.UTF_8)));
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
        level.setBlockAndUpdate(pos, BuiltInRegistries.BLOCK
                .get(ResourceLocation.fromNamespaceAndPath("computercraft", "computer_advanced")).defaultBlockState());
        var tag = new CompoundTag();
        tag.putInt("ComputerId", id);
        tag.putBoolean("On", true);
        level.getBlockEntity(pos).loadWithComponents(tag, level.registryAccess());
    }

    String label() {
        return onServer(() -> {
            var level = mc().getSingleplayerServer().overworld();
            return level.getBlockEntity(computer).saveWithoutMetadata(level.registryAccess()).getString("Label");
        });
    }

    void join(ServerPlayer me) {
        var server = me.server;
        var profile = new GameProfile(UUID.randomUUID(), "Bob");
        var cookie = CommonListenerCookie.createInitial(profile, false);
        bob = new ServerPlayer(server, me.serverLevel(), profile, cookie.clientInformation());
        var connection = new Connection(PacketFlow.SERVERBOUND);
        new EmbeddedChannel(connection);
        server.getPlayerList().placeNewPlayer(connection, bob, cookie);
        bob.getInventory().setItem(0, new ItemStack(ModContent.CELLPHONE));
        var at = base.offset(-3, 0, 4);
        bob.teleportTo(me.serverLevel(), at.getX() + 0.5, at.getY(), at.getZ() + 0.5, 0, 0);
    }

    void useItem() {
        then(5, "use the phone", () -> server(player -> player.gameMode.useItem(player, player.serverLevel(),
                player.getMainHandItem(), InteractionHand.MAIN_HAND)));
        await("the phone screen", () -> mc().screen instanceof CellScreen);
    }

    // ---- the script ----

    void script() {
        resize(SIZES[2]);
        onPlayer(40, "build", this::build);
        // -Dtrunkline.cell.only=networks,secure runs those groups alone, with no more set up than they need.
        var only = System.getProperty("trunkline.cell.only");
        var groups = only == null ? List.<String>of() : List.of(only.split(","));
        if (only != null && List.of("networks", "tooltips", "tabs", "calls", "setup", "apps4").containsAll(groups)) {
            onlyGroups(groups);
            finish();
            return;
        }
        await("the server computer", 2400, () -> {
            var label = label();
            if (label.startsWith("E ")) LOG.error("computer: {}", label);
            return label.startsWith("ready ") || label.startsWith("E ");
        });
        then(1, "carrier", () -> {
            var label = label();
            check(label.startsWith("ready "), "the computer runs pbxd and webd: " + label);
            server = label.replace("ready ", "");
            onServer(() -> {
                var level = mc().getSingleplayerServer().overworld();
                NetworkService.current().changeSettings(Positions.node(level, accessPoint),
                        Map.of("ssid", "Home", "key", KEY, "carrier", server, "range", "24"));
                return null;
            });
        });
        firstRun();
        if (only != null) {
            if (groups.contains("networks")) networks();
            if (groups.contains("secure")) secureSite();
            if (groups.contains("pin")) pin();
            if (groups.contains("plan")) plan();
            if (groups.contains("caller")) callers();
            if (groups.contains("dev4")) platform();
            if (groups.contains("rough")) rough();
            finish();
            return;
        }
        networks();
        tooltips();
        calls();
        web();
        settings();
        guide();
        secureSite();
        resume();
        toasts();
        sizes();
        deskPhone();
        finish();
    }

    void finish() {
        then(10, "finish", () -> {
            results.add("Phone screen checks: " + checks + " run, " + failures + " failed");
            try {
                Files.write(new File(directory, "results.txt").toPath(), results);
            } catch (IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
            LOG.info("Phone screen checks: {} run, {} failed", checks, failures);
            mc().stop();
        });
    }

    /** A phone on the Wi-Fi "Home", with no number, mail or second player. */
    void onlyGroups(List<String> groups) {
        then(1, "Home", () -> setting(accessPoint, Map.of("ssid", "Home", "key", KEY, "range", "24")));
        onPlayer(10, "take the phone", player -> {
            player.getInventory().clearContent();
            player.getInventory().setItem(player.getInventory().selected, new ItemStack(ModContent.CELLPHONE));
            stand(player, base, accessPoint);
        });
        useItem();
        then(5, "quiet and on Home", () -> {
            check(mc().options.getSoundSourceVolume(net.minecraft.sounds.SoundSource.MASTER) == 0
                    && mc().options.getSoundSourceVolume(net.minecraft.sounds.SoundSource.MUSIC) == 0,
                    "the test client is silent");
            mine = UUID.fromString(((CellScreen) mc().screen).view().phone());
            asMe((s, p) -> {
                s.join(p, mine, "Home", KEY);
                return null;
            });
        });
        await("online", () -> state().online());
        if (groups.contains("networks")) networks();
        if (groups.contains("tooltips")) tooltips();
        if (groups.contains("tabs")) tabs();
        if (groups.contains("calls")) callFeatures();
        if (groups.contains("setup")) setUp();
        if (groups.contains("apps4")) appTools();
    }

    /** A secure site at {@code domain} serving an example app. */
    private String appSite(String domain, String example, String manifest) {
        String page;
        try {
            var root = directory.getAbsoluteFile();
            while (!new File(root, "examples/" + example + "/index.html").isFile()) root = root.getParentFile();
            page = Files.readString(new File(root, "examples/" + example + "/index.html").toPath());
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
        return """
                local ok, problem = pcall(function()
                  local net = require('trunkline.net')
                  local secure = require('trunkline.secure')
                  local registry = require('trunkline.registry')
                  local address
                  repeat
                    sleep(0.5)
                    address = net.localAddress()
                  until address
                  assert(registry.register('%DOMAIN%'))
                  assert(registry.setRecords('%DOMAIN%', { { n = '%DOMAIN%', t = 'A', a = address, ttl = 60 } }))
                  local certificate = assert(secure.newCert('%DOMAIN%'))
                  local page = [==[""".replace("%DOMAIN%", domain) + page + """
                ]==]
                """ + SERVE + """
                  local scheduler = net.scheduler(function(err) os.setComputerLabel('E ' .. tostring(err)) end)
                  assert(net.serve(443, function(conn)
                    serve(conn, certificate, function(request, response)
                      response.headers['Content-Type'] = 'text/html'
                      response.body = page
                      if request.path == '/.well-known/trunkline-app.json' then
                        response.headers['Content-Type'] = 'application/json'
                        response.body = '%MANIFEST%'
                      end
                    end)
                  end, { scheduler = scheduler }))
                  os.setComputerLabel('ready')
                  scheduler:run()
                end)
                if not ok then os.setComputerLabel('E ' .. tostring(problem)) end
                """.replace("%MANIFEST%", manifest);
    }

    private String labelAt(BlockPos pos) {
        return onServer(() -> {
            var level = mc().getSingleplayerServer().overworld();
            return level.getBlockEntity(pos).saveWithoutMetadata(level.registryAccess()).getString("Label");
        });
    }

    /** What only the network does to a phone: a text received, a call missed. */
    private static void happened(dev.trunkline.mod.cell.PhoneData data, String method, Class<?>[] types,
            Object... args) {
        call(data, method, types, args);
    }

    /** Pictures of the phone as it is with no app, and with the two example apps (-PcellOnly=apps4). */
    void appTools() {
        await("the app sites", 2400, () -> labelAt(computer).equals("ready") && labelAt(authority).equals("ready"));
        click("nav-home");
        picture("look-home-bare");
        then(5, "put the phone away", () -> mc().setScreen(null));
        onPlayer(10, "a SIM which offers both apps", player -> {
            var card = new ItemStack(ModContent.SIM_CARD);
            var sims = dev.trunkline.mod.cell.Sims.get(player.server);
            sims.write(card, new dev.trunkline.core.phone.PhoneConfig("205", null, "10.9.9.9", "sim.205",
                    "secret".getBytes(StandardCharsets.UTF_8)),
                    new dev.trunkline.mod.cell.SimSetup("Alex", List.of(), "", List.of(
                            new dev.trunkline.mod.cell.SimSetup.Contact("Ann Miller", "101")),
                            List.of("dial.craft", "tools.craft")));
            sims.insert(player.getMainHandItem(), card, mine);
        });
        useItem();
        page("sim");
        await("both apps looked at", 2400, () -> find("sim-install") != null);
        then(100, "both are read", () -> {
        });
        everySize("look-hello");
        click("sim-install");
        await("installed", 1200, () -> installed().size() == 2);
        click("sim-done");
        page("home");
        then(10, "two texts and a missed call", () -> asMe((s, p) -> {
            var data = s.data(p, mine);
            long at = System.currentTimeMillis() / 1000;
            var text = new Class<?>[] { String.class, String.class, String.class, long.class, boolean.class,
                    String.class };
            happened(data, "addIncoming", text, "a", "102", "See you at the harbour", at - 900, false, "10.0.0.7");
            happened(data, "addIncoming", text, "b", "101", "Are the planks ready?", at - 60, true, "10.0.0.8");
            happened(data, "addRecent", new Class<?>[] { String.class, boolean.class, boolean.class, long.class,
                    int.class, boolean.class }, "101", false, false, at - 300, 0, true);
            data.missedCall();
            s.block(p, mine, "109", true);
            return null;
        }));
        then(20, "home with badges", () -> {
        });
        everySize("look-home");
        click("app-messages");
        page("messages");
        everySize("look-texts");
        tap("open a text", () -> "text-" + cellScreen().view().texts().getFirst().key());
        page("text");
        picture("look-text");
        click("nav-home");
        click("app-phone");
        everySize("look-numberpad");
        click("nav-home");
        click("app-settings");
        everySize("look-settings");
        click("set-contacts");
        picture("look-settings-contacts");
        click("nav-back");
        click("set-calls");
        everySize("look-settings-calls");
        click("nav-home");
        for (var app : List.of("dial.craft", "tools.craft")) {
            then(10, "open " + app, () -> {
                var target = find("webapp-" + appId(app));
                check(target != null, "the app's tile is on the home screen");
                if (target == null) return;
                point(target.x() + target.width() / 2.0, target.y() + target.height() / 2.0);
                mouse(GLFW.GLFW_PRESS);
                mouse(GLFW.GLFW_RELEASE);
            });
            page("web");
            await("the app's page", 1200, () -> view().view().web().allowed() > 0 && !view().view().web().loading());
            String name = app.startsWith("dial") ? "dialler" : "messages";
            everySize("look-" + name);
            for (var screen : app.startsWith("dial") ? List.of("recents", "one?peer=101", "contacts", "quiet")
                    : List.of("thread?peer=101", "new")) {
                link("#" + screen);
                await(screen, () -> view().view().web().screen().equals(screen));
                picture("look-" + name + "-" + screen.split("[?]")[0]);
            }
            click("nav-home");
            page("home");
        }
    }

    /** "Set up this phone" from a page of the bank, and the search box of the start page. */
    void setUp() {
        await("the server computer", 2400, () -> label().startsWith("ready "));
        then(1, "no prefix", () -> server = "");
        click("nav-home");
        click("app-settings");
        click("set-search");
        page("search");
        write("engine", "find.craft");
        picture("setup-search-settings");
        click("engine-save");
        page("settings");
        click("nav-home");
        click("app-web");
        page("web");
        await("the search box", () -> find("web-search") != null);
        picture("setup-web-start");
        visit("https://bank.craft/setup", "Your account");
        then(2, "tap the link", () -> ((dev.trunkline.client.phone.CellScreen) mc().screen)
                .offerSetup("trunkline:join?code=ABCDEFGHJKLM"));
        page("setup");
        await("the list", () -> find("setup-confirm") != null);
        everySize("setup-sheet");
        click("setup-number");
        click("setup-confirm");
        await("done", () -> find("setup-done") != null);
        picture("setup-done");
        resize(SIZES[0]);
        picture("setup-done-320x240");
        resize(SIZES[2]);
        click("setup-done");
        page("web");
    }

    ServerPlayer carol;
    UUID carols;

    String ipOf(ServerPlayer player, UUID phone) {
        return onServer(() -> "ip:" + cells().state(player, phone).address().replaceFirst("/.*", ""));
    }

    void act(Supplier<ServerPlayer> who, Supplier<UUID> phone,
            Supplier<dev.trunkline.mod.gui.phone.PhoneAction> action) {
        then(20, "another phone acts", () -> onServer(() -> {
            if (!cells().control(who.get(), phone.get(), action.get())) LOG.warn("refused: {}", action.get());
            return null;
        }));
    }

    String firstCall(ServerPlayer player, UUID phone) {
        return cells().calls(player, phone).getFirst().callId();
    }

    dev.trunkline.mod.gui.phone.CallViews.CallsRow callsRow() {
        return ((CellScreen) mc().screen).view().calls();
    }

    /** Run alone (-PcellOnly=calls): waiting, swap, conference, transfer, block and the call settings. */
    void callFeatures() {
        onPlayer(20, "Bob and Carol", player -> {
            join(player);
            var server = player.server;
            var profile = new GameProfile(UUID.randomUUID(), "Carol");
            var cookie = CommonListenerCookie.createInitial(profile, false);
            carol = new ServerPlayer(server, player.serverLevel(), profile, cookie.clientInformation());
            var connection = new Connection(PacketFlow.SERVERBOUND);
            new EmbeddedChannel(connection);
            server.getPlayerList().placeNewPlayer(connection, carol, cookie);
            carol.getInventory().setItem(0, new ItemStack(ModContent.CELLPHONE));
            var at = base.offset(-2, 0, 3);
            carol.teleportTo(player.serverLevel(), at.getX() + 0.5, at.getY(), at.getZ() + 0.5, 0, 0);
        });
        then(40, "their phones join", () -> onServer(() -> {
            theirs = cells().phonesOf(bob).getFirst();
            carols = cells().phonesOf(carol).getFirst();
            cells().join(bob, theirs, "Home", KEY);
            cells().join(carol, carols, "Home", KEY);
            return null;
        }));
        await("all online", 1200, () -> state().online() && bobState().online()
                && onServer(() -> cells().state(carol, carols).online()));
        then(5, "contacts", () -> {
            var b = ipOf(bob, theirs);
            var c = ipOf(carol, carols);
            asMe((s, p) -> {
                s.saveContact(p, mine, new dev.trunkline.mod.cell.PhoneData.Contact(0, "Bob Miller", b, ""));
                s.saveContact(p, mine, new dev.trunkline.mod.cell.PhoneData.Contact(0, "Carol", c, ""));
                return null;
            });
        });
        // One call, then a second caller.
        then(20, "Bob calls", () -> {
            var me = asMe((s, p) -> "ip:" + s.state(p, mine).address().replaceFirst("/.*", ""));
            onServer(() -> cells().dial(bob, theirs, me));
        });
        page("call");
        await("ringing", 1200, () -> view().view().call().state().equals("ringing_in"));
        click("answer");
        expect("answered", () -> view().view().call().state().equals("active"));
        everySize("calls-one");
        then(20, "Carol calls", () -> {
            var me = asMe((s, p) -> "ip:" + s.state(p, mine).address().replaceFirst("/.*", ""));
            onServer(() -> cells().dial(carol, carols, me));
        });
        await("waiting", 1200, () -> find("waiting-hold") != null);
        everySize("calls-waiting");
        click("waiting-hold");
        expect("two calls", () -> find("swap") != null && callsRow().lines().size() == 2);
        everySize("calls-held");
        click("swap");
        expect("swapped", () -> callsRow().lines().stream().anyMatch(l -> l.held() && l.name().equals("Carol")));
        click("call-more");
        picture("calls-more");
        click("join-calls");
        expect("a conference", () -> find("add-person") != null && callsRow().lines().size() == 2
                && callsRow().lines().stream().allMatch(l -> l.hosting() && !l.held()));
        then(60, "everyone is told", () -> {
        });
        everySize("calls-conference");
        click("hangup");
        expect("all over", () -> callsRow().lines().isEmpty());
        // Bob transfers me to Carol: nothing happens until Connect.
        click("nav-home");
        then(80, "Bob calls again", () -> {
            var me = asMe((s, p) -> "ip:" + s.state(p, mine).address().replaceFirst("/.*", ""));
            onServer(() -> cells().dial(bob, theirs, me));
        });
        page("call");
        await("ringing", 1200, () -> view().view().call().state().equals("ringing_in"));
        click("answer");
        await("Bob hears the answer", 600, () -> onServer(() -> cells().calls(bob, theirs).stream()
                .anyMatch(c -> c.state() == dev.trunkline.core.phone.PhoneState.ACTIVE)));
        then(20, "Bob transfers", () -> {
            var c = ipOf(carol, carols);
            onServer(() -> cells().control(bob, theirs,
                    new dev.trunkline.mod.gui.phone.PhoneAction.Transfer(firstCall(bob, theirs), c)));
        });
        await("the question", 800, () -> find("connect") != null);
        everySize("calls-offer");
        click("connect");
        await("Carol rings", 800, () -> onServer(() -> !cells().calls(carol, carols).isEmpty()));
        act(() -> carol, () -> carols, () -> new dev.trunkline.mod.gui.phone.PhoneAction.Answer(
                firstCall(carol, carols)));
        expect("talking with Carol alone", () -> callsRow().lines().size() == 1
                && view().view().call().state().equals("active"));
        click("call-more");
        click("transfer");
        picture("calls-transfer-picker");
        click("sheet-no");
        click("hangup");
        // Do not disturb and a missed call, then the badge, the contact card and the call settings.
        click("nav-home");
        then(20, "quiet", () -> asMe((s, p) -> {
            s.doNotDisturb(p, mine, true);
            return null;
        }));
        then(80, "Bob calls", () -> {
            var me = asMe((s, p) -> "ip:" + s.state(p, mine).address().replaceFirst("/.*", ""));
            onServer(() -> cells().dial(bob, theirs, me));
        });
        await("missed", 800, () -> view().view().prefs().missed() == 1);
        picture("calls-home-missed");
        click("app-settings");
        click("set-calls");
        page("calls");
        click("forward-2");
        everySize("calls-settings");
        click("nav-home");
        click("app-phone");
        click("tab-recents");
        expect("looked at", () -> view().view().prefs().missed() == 0);
        picture("calls-recents");
        click("tab-keypad");
        everySize("calls-keypad");
        click("nav-home");
        // The banner over the game, and the guide.
        then(80, "close the phone", () -> {
            asMe((s, p) -> {
                s.doNotDisturb(p, mine, false);
                return null;
            });
            mc().setScreen(null);
        });
        then(20, "Bob calls", () -> {
            var me = asMe((s, p) -> "ip:" + s.state(p, mine).address().replaceFirst("/.*", ""));
            onServer(() -> cells().dial(bob, theirs, me));
        });
        await("the banner", 800, () -> PhoneClient.ringing() != null);
        picture("calls-banner");
        then(20, "Bob gives up", () -> onServer(() -> {
            cells().hangup(bob, theirs);
            return null;
        }));
        // The phone block: its page with a call and a second caller.
        then(80, "the desk phone", () -> server(player -> {
            stand(player, desk.offset(0, 0, -2), desk);
            PhoneScreens.of(player.server).openDesk(player, desk);
        }));
        await("the desk phone", () -> mc().screen instanceof DeskPhoneScreen);
        then(40, "Bob calls the block", () -> onServer(() -> {
            var node = Positions.node(mc().getSingleplayerServer().overworld(), desk);
            var address = NetworkService.current().engine().builtinHost(node).interfaces().getFirst().address()
                    .address().toString();
            return cells().dial(bob, theirs, "ip:" + address);
        }));
        await("the block rings", 800, () -> find("answer") != null);
        click("answer");
        await("talking", 800, () -> find("call-more") != null);
        everySize("calls-desk");
    }

    dev.trunkline.mod.gui.phone.PhoneView.WebRow webRow() {
        return ((CellScreen) mc().screen).view().web();
    }

    void visit(String path, String title) {
        click("url-box");
        then(2, "erase", () -> {
            key(GLFW.GLFW_KEY_END);
            for (int i = 0; i < 80; i++) key(GLFW.GLFW_KEY_BACKSPACE);
        });
        then(2, "address " + path, () -> (server + path).codePoints().forEach(c -> call(mc().keyboardHandler,
                "charTyped", new Class<?>[] { long.class, int.class, int.class }, mc().getWindow().getWindow(), c, 0)));
        press(GLFW.GLFW_KEY_ENTER);
        await("the page " + title, () -> webRow().title().equals(title) && !webRow().loading());
    }

    /** The start page and the browser's tabs, with pictures of them and of the toolbar. */
    void tabs() {
        await("the server computer", 2400, () -> label().startsWith("ready "));
        then(1, "its address", () -> server = label().replace("ready ", ""));
        click("nav-home");
        click("app-web");
        page("web");
        expect("the browser opens on the start page", () -> webRow().address().isEmpty() && webRow().tabs().size() == 1);
        picture("web-start-empty");
        visit("", "Town news");
        click("web-more");
        click("web-keep");
        click("web-tabs");
        page("tabs");
        click("new-tab");
        page("web");
        expect("a new tab is on the start page",
                () -> webRow().tabs().size() == 2 && webRow().address().isEmpty());
        visit("/mine.html", "The mine");
        picture("web-toolbar");
        resize(SIZES[0]);
        picture("web-toolbar-320x240");
        click("web-tabs");
        page("tabs");
        picture("web-tabs-320x240");
        resize(SIZES[2]);
        picture("web-tabs");
        then(2, "first tab", () -> {
        });
        click("tab-1");
        page("web");
        expect("the first tab still has its page", () -> webRow().title().equals("Town news"));
        click("web-start");
        expect("the start page button works", () -> webRow().address().isEmpty() && webRow().canBack());
        picture("web-start");
        resize(SIZES[0]);
        picture("web-start-320x240");
        resize(SIZES[2]);
        click("web-back");
        expect("back returns to the page", () -> webRow().title().equals("Town news"));
        click("web-tabs");
        page("tabs");
        click("close-tab-2");
        expect("a tab closes", () -> webRow().tabs().size() == 1);
        click("nav-home");
    }

    /** Whether the script brings in the second player: decided as the steps are listed, before any has run. */
    boolean withBob;

    void firstRun() {
        withBob = true;
        onPlayer(10, "take the phone", player -> {
            player.getInventory().clearContent();
            player.getInventory().setItem(player.getInventory().selected, new ItemStack(ModContent.CELLPHONE));
            stand(player, base, accessPoint);
        });
        useItem();
        then(1, "quiet", () -> check(mc().options.getSoundSourceVolume(net.minecraft.sounds.SoundSource.MASTER) == 0
                && mc().options.getSoundSourceVolume(net.minecraft.sounds.SoundSource.MUSIC) == 0,
                "the test client is silent"));
        then(5, "phone id", () -> mine = UUID.fromString(((CellScreen) mc().screen).view().phone()));
        expect("using the item opens the phone without signal",
                () -> mc().screen instanceof CellScreen s && s.view().signal() == 0);
        picture("cell-home-nosignal");

        click("open-networks");
        page("networks");
        await("the network list", () -> find("network-Home") != null);
        picture("cell-networks");
        click("network-Home");
        page("join");
        write("key", "wrong-pass");
        click("join");
        expect("a wrong password is refused in words",
                () -> ((CellScreen) mc().screen).joinProblem().equals("Wrong password. Try again."));
        picture("cell-join-wrong");
        write("key", KEY);
        press(GLFW.GLFW_KEY_ENTER);
        page("networks");
        expect("Enter joins with the right password", () -> "Home".equals(state().network()) && state().online());
        click("nav-home");
        page("home");
        await("signal", () -> mc().screen instanceof CellScreen s && s.view().signal() > 0
                && !s.view().carrier().isEmpty());
        picture("cell-home-setup");

        click("get-number");
        page("getnumber");
        write("name", "Alex");
        picture("cell-getnumber");
        click("signup");
        expect("Get a number gets one from the shipped exchange", () -> state().number() != null && state().registered());
        await("the number shown", () -> find("done") != null);
        picture("cell-getnumber-done");
        click("done");
        page("home");

        // Bob: a second player with a phone of his own.
        onPlayer(5, "Bob joins", this::join);
        await("Bob's phone", () -> onServer(() -> !cells().phonesOf(bob).isEmpty()));
        then(5, "Bob connects", () -> onServer(() -> {
            theirs = cells().phonesOf(bob).getFirst();
            cells().join(bob, theirs, "Home", KEY);
            return null;
        }));
        await("Bob online", () -> bobState().online());
        then(5, "Bob signs up", () -> onServer(() -> {
            cells().signUp(bob, theirs, "", "Bob");
            return null;
        }));
        await("Bob's number", () -> bobState().number() != null && bobState().registered());
    }

    BlockPos tower;
    BlockPos cafe;

    dev.trunkline.mod.cell.CellService.Known known(String ssid) {
        return asMe((s, p) -> s.knownNetworks(p, mine).stream().filter(k -> k.ssid().equals(ssid)).findFirst()
                .orElse(null));
    }

    boolean manual() {
        return asMe((s, p) -> s.manual(p, mine));
    }

    void setting(BlockPos pos, Map<String, String> settings) {
        onServer(() -> {
            var level = mc().getSingleplayerServer().overworld();
            NetworkService.current().changeSettings(Positions.node(level, pos), settings);
            return null;
        });
    }

    /** At 720p with GUI scale 2, then back. */
    void networksPicture(String name) {
        resize(SIZES[1]);
        picture(name);
        resize(SIZES[2]);
    }

    void networks() {
        onPlayer(5, "a tower and a cafe", player -> {
            tower = base.offset(0, 1, 4);
            place(player, tower, ModContent.RADIO_TOWER);
            cafe = base.offset(-4, 0, 8);
            place(player, cafe, ModContent.ACCESS_POINT);
        });
        then(5, "name them", () -> {
            setting(tower, Map.of("channel", "Hilltop", "key", "tower-key"));
            setting(cafe, Map.of("ssid", "Cafe"));
        });
        then(5, "join the tower once, then automatic", () -> asMe((s, p) -> {
            s.join(p, mine, "Hilltop", "tower-key");
            s.leave(p, mine);
            return null;
        }));
        expect("the phone goes back to Wi-Fi by itself", () -> "Home".equals(state().network())
                && "ap".equals(state().kind()) && state().online());
        click("app-settings");
        page("settings");
        click("set-networks");
        page("networks");
        await("the lists", () -> find("known-Hilltop") != null && find("network-Cafe") != null);
        expect("no button to choose automatically while the phone does", () -> find("automatic") == null);
        networksPicture("cell-networks-known");

        click("network-Cafe");
        expect("a network picked by hand is used and remembered",
                () -> "Cafe".equals(state().network()) && manual() && known("Cafe") != null);
        await("the footer button", () -> find("automatic") != null);
        networksPicture("cell-networks-manual");
        click("automatic");
        expect("Choose automatically goes back to the known Wi-Fi",
                () -> "Home".equals(state().network()) && !manual() && find("automatic") == null);

        click("network-more-Hilltop");
        networksPicture("cell-networks-options");
        click("auto");
        expect("auto-connect can be switched off", () -> !known("Hilltop").auto());
        click("network-more-Hilltop");
        click("forget");
        expect("forgetting asks nothing and offers undo",
                () -> known("Hilltop") == null && find("toast-undo") != null);
        networksPicture("cell-networks-forgotten");
        click("toast-undo");
        expect("undo brings it back as it was", () -> known("Hilltop") != null && !known("Hilltop").auto()
                && known("Hilltop").password());

        click("known-Hilltop");
        expect("tapping a known network joins it without typing",
                () -> "Hilltop".equals(state().network()) && "tower".equals(state().kind()));
        await("the tower on screen", () -> mc().screen instanceof CellScreen s && s.view().kind().equals("tower"));
        networksPicture("cell-networks-tower");
        click("join-open");
        expect("joining open networks can be switched off",
                () -> !asMe((s, p) -> s.data(p, mine).wifi().openNetworks()));
        click("join-open");
        expect("and on again", () -> asMe((s, p) -> s.data(p, mine).wifi().openNetworks()));
        click("automatic");
        expect("Wi-Fi again", () -> "Home".equals(state().network()));

        click("network-more-Hilltop");
        click("auto");
        expect("auto-connect can be switched on again", () -> known("Hilltop").auto());
        then(5, "Home gets another password", () -> setting(accessPoint, Map.of("key", "moved-on")));
        expect("the tower takes over and the old password is marked", () -> "Hilltop".equals(state().network())
                && known("Home").changed());
        await("the mark on screen", () -> find("known-Home") != null && mc().screen instanceof CellScreen s
                && s.view().known().stream().anyMatch(k -> k.ssid().equals("Home") && k.changed()));
        networksPicture("cell-networks-changed");
        then(5, "the old password again", () -> setting(accessPoint, Map.of("key", KEY)));
        click("known-Home");
        page("join");
        write("key", KEY);
        click("join");
        page("networks");
        expect("typing it once more connects", () -> "Home".equals(state().network()) && !known("Home").changed());
        // Bob's phone marked it too while it was wrong: it needs typing there as well.
        if (withBob) {
            then(5, "Bob types it again", () -> onServer(() -> {
                cells().join(bob, theirs, "Home", KEY);
                return null;
            }));
            await("Bob back online", () -> bobState().online() && "Home".equals(bobState().network()));
        }
        then(5, "tidy up", () -> server(player -> {
            var level = player.serverLevel();
            level.setBlockAndUpdate(tower, net.minecraft.world.level.block.Blocks.AIR.defaultBlockState());
            level.setBlockAndUpdate(cafe, net.minecraft.world.level.block.Blocks.AIR.defaultBlockState());
        }));
        click("nav-home");
        page("home");
    }

    /** Points at a button and checks that its tip is drawn beside it, inside the window. */
    void hover(String id, String picture, boolean bottomBar) {
        await(id, 200, () -> find(id) != null);
        then(10, "point at " + id, () -> {
            var target = find(id);
            point(target.x() + target.width() / 2.0, target.y() + target.height() / 2.0);
        });
        then(15, "tip of " + id, () -> {
            var screen = (PhoneShell) mc().screen;
            var target = find(id);
            float zoom = screen.zoom();
            double left = target.x() * zoom, top = target.y() * zoom;
            double right = left + target.width() * zoom, bottom = top + target.height() * zoom;
            int[] tip = screen.tooltipBox();
            var window = mc().getWindow();
            boolean inside = tip != null && tip[0] >= 0 && tip[1] >= 0 && tip[0] + tip[2] <= window.getGuiScaledWidth()
                    && tip[1] + tip[3] <= window.getGuiScaledHeight();
            // Across it overlaps the button; up or down it is within a few pixels and does not cover it.
            boolean across = tip != null && tip[0] < right && tip[0] + tip[2] > left;
            boolean above = tip != null && tip[1] + tip[3] <= top + 1 && top - tip[1] - tip[3] <= 10;
            boolean below = tip != null && tip[1] >= bottom - 1 && tip[1] - bottom <= 10;
            check(inside && across && (above || !bottomBar && below), picture + ": tip of " + id
                    + " beside it at zoom " + zoom + " (button " + (int) left + "," + (int) top + "-" + (int) right + ","
                    + (int) bottom + ", tip " + java.util.Arrays.toString(tip) + ")");
            shot(picture);
        });
    }

    void tooltips() {
        contactsPage();
        // At 720p, GUI scales 1, 2 and 3 draw the phone at twice, once and two thirds its size.
        for (var scale : new String[] { "1", "2", "3" }) {
            resize(new String[] { "720p-scale" + scale, "1280", "720", scale });
            var tag = "tip-scale" + scale + "-";
            hover("nav-back", tag + "back", true);
            hover("nav-home", tag + "home", true);
            hover("add", tag + "header", false);
            click("add");
            page("edit");
            hover("name-box", tag + "textbox", false);
            click("nav-back");
            page("contacts");
        }
        then(2, "keyboard focus only", () -> {
            point(2, 2);
            key(GLFW.GLFW_KEY_TAB);
        });
        then(10, "no tip", () -> check(((PhoneShell) mc().screen).tooltipBox() == null,
                "no tip for a button which only has the keyboard focus"));
        click("nav-home");
        page("home");
        then(5, "the desk phone", () -> server(player -> {
            stand(player, desk.offset(0, 0, -2), desk);
            PhoneScreens.of(player.server).openDesk(player, desk);
        }));
        await("the desk phone", () -> mc().screen instanceof DeskPhoneScreen);
        for (var size : SIZES) {
            resize(size);
            picture("desk-tabs-" + size[0]);
            then(2, "tab fits", () -> {
                var tab = (dev.trunkline.client.ui.Btn) find("tab-setup");
                check(tab.width() >= mc().font.width(tab.label()) + 8, "the Number tab fits at " + size[0]);
            });
        }
        then(5, "back to the phone", () -> {
            mc().setScreen(null);
            server(player -> stand(player, base, accessPoint));
        });
        useItem();
    }

    /** The stored contacts, from the home screen. */
    private void contactsPage() {
        click("app-settings");
        page("settings");
        click("set-contacts");
        page("contacts");
    }

    void calls() {
        click("nav-home");
        click("app-phone");
        page("phone");
        picture("cell-phone-keypad");
        then(2, "type the number on the keys", () -> {
        });
        then(2, "number", () -> {
        });
        click("number-box");
        then(2, "type", () -> bobState().number().codePoints().forEach(c -> call(mc().keyboardHandler, "charTyped",
                new Class<?>[] { long.class, int.class, int.class }, mc().getWindow().getWindow(), c, 0)));
        click("call");
        page("call");
        await("ringing at Bob", () -> bobState().call() != null && bobState().call().state().equals("ringing_in"));
        picture("cell-call-outgoing");
        then(5, "Bob answers", () -> onServer(() -> cells().answer(bob, theirs, cells().state(bob, theirs).call()
                .callId())));
        await("active", () -> ((CellScreen) mc().screen).view().call().state().equals("active"));
        then(40, "talk", () -> {
        });
        picture("cell-call-active");
        click("mute");
        expect("Mute mutes", () -> state().call().muted());
        click("hangup");
        expect("Hang up ends it", () -> state().call() == null || !state().call().state().equals("active"));
        await("call over", 600, () -> mc().screen instanceof CellScreen s && (!s.pageName().equals("call")
                || s.view().call().state().equals("ended")));
        click("nav-home");
        page("home");

        // Incoming with the screen closed: the banner and its key.
        then(60, "close the phone", () -> mc().setScreen(null));
        then(5, "Bob calls", () -> onServer(() -> cells().dial(bob, theirs, state_number())));
        await("the banner", () -> PhoneClient.ringing() != null);
        then(3, "microphone", () -> check(!state().call().consented(), "ringing opens no microphone"));
        picture("cell-banner");
        press(GLFW.GLFW_KEY_Y);
        expect("the accept key answers", () -> state().call().state().equals("active") && state().call().consented());
        useItem();
        page("call");
        click("hangup");
        await("call over", 600, () -> state().call() == null || !state().call().state().equals("active"));
        click("nav-home");
        page("home");

        // Incoming with the screen open: full screen, declined.
        then(80, "Bob calls again", () -> onServer(() -> cells().dial(bob, theirs, state_number())));
        page("call");
        await("ringing", () -> ((CellScreen) mc().screen).view().call().state().equals("ringing_in"));
        picture("cell-call-incoming");
        click("decline");
        expect("Decline declines", () -> state().call() == null || !state().call().state().equals("ringing_in"));
        await("call over", 600, () -> mc().screen instanceof CellScreen s && (!s.pageName().equals("call")
                || !s.view().call().state().equals("ringing_in")));
        click("nav-home");
        page("home");
        click("app-phone");
        await("recents", () -> ((CellScreen) mc().screen).view().recents().size() >= 3);
        picture("cell-phone-recents");
    }

    String myNumber;

    String state_number() {
        if (myNumber == null) {
            var id = mc().player.getUUID();
            var player = mc().getSingleplayerServer().getPlayerList().getPlayer(id);
            myNumber = cells().state(player, mine).number();
        }
        return myNumber;
    }

    void web() {
        click("nav-home");
        click("app-web");
        page("web");
        picture("cell-web-start");
        click("url-box");
        then(2, "address", () -> server.codePoints().forEach(c -> call(mc().keyboardHandler, "charTyped",
                new Class<?>[] { long.class, int.class, int.class }, mc().getWindow().getWindow(), c, 0)));
        press(GLFW.GLFW_KEY_ENTER);
        await("the page", () -> ((CellScreen) mc().screen).view().web().title().equals("Town news"));
        expect("the shipped web server's page is shown", () -> ((CellScreen) mc().screen).view().web().status() == 200);
        picture("cell-web-page");
        click("web-more");
        click("web-keep");
        expect("the page is bookmarked", () -> asMe((s, p) -> s.bookmarks(p, mine)).size() == 1);
        // The guest book link: keyboard, Right picks the second link of a paragraph, the list item is its own.
        then(3, "follow a link by keyboard", () -> {
            var screen = (CellScreen) mc().screen;
            var blocks = screen.view().web().blocks();
            for (int i = 0; i < blocks.size(); i++) {
                if (blocks.get(i).spans().stream().anyMatch(s -> s.link().endsWith("/hello"))) {
                    screen.rootComponent().focusHandler().focus(find("block-" + i),
                            io.wispforest.owo.ui.core.Component.FocusSource.KEYBOARD_CYCLE);
                }
            }
            key(GLFW.GLFW_KEY_ENTER);
        });
        await("the guest book", () -> ((CellScreen) mc().screen).view().web().address().endsWith("/hello")
                && !((CellScreen) mc().screen).view().web().loading());
        then(10, "find the form", () -> {
        });
        then(2, "fill the form", () -> {
            var fields = ((CellScreen) mc().screen).view().web().forms().getFirst().fields();
            for (int i = 0; i < fields.size(); i++) {
                if (fields.get(i).name().equals("name")) formName = i;
                if (fields.get(i).type().equals("submit")) formSubmit = i;
            }
        });
        then(2, "click the field", () -> {
            var target = find("f0-" + formName + "-box");
            point(target.x() + 3, target.y() + 3);
            mouse(GLFW.GLFW_PRESS);
            mouse(GLFW.GLFW_RELEASE);
        });
        type("Alex");
        picture("cell-web-form");
        then(2, "submit", () -> {
            var target = find("f0-" + formSubmit);
            point(target.x() + 10, target.y() + 8);
            mouse(GLFW.GLFW_PRESS);
            mouse(GLFW.GLFW_RELEASE);
        });
        await("greeting", () -> ((CellScreen) mc().screen).view().web().blocks().stream()
                .flatMap(b -> b.spans().stream()).anyMatch(s -> s.text().contains("Alex")));
        expect("the form reached the server", () -> ((CellScreen) mc().screen).view().web().blocks().stream()
                .flatMap(b -> b.spans().stream()).anyMatch(s -> s.text().contains("Hello Alex")));
        click("web-back");
        await("back", () -> !((CellScreen) mc().screen).view().web().loading());
        click("web-more");
        click("bookmarks");
        page("bookmarks");
        picture("cell-web-bookmarks");
        click("nav-home");
    }

    int formName;
    int formSubmit;

    void settings() {
        click("app-settings");
        page("settings");
        picture("cell-settings");
        click("set-number");
        page("number");
        picture("cell-settings-number");
        click("nav-back");
        click("set-sound");
        page("sound");
        click("tone-2");
        click("silent");
        expect("sound settings are stored", () -> state().settings().ringtone() == 2 && state().settings().silent());
        picture("cell-settings-sound");
        click("help");
        picture("cell-settings-help");
        press(GLFW.GLFW_KEY_ESCAPE);
        click("nav-back");
        click("set-wallpaper");
        page("wallpaper");
        click("wall-1");
        expect("the wallpaper is stored", () -> state().settings().wallpaper() == 1);
        picture("cell-settings-wallpaper");
        click("nav-back");
        click("set-about");
        page("about");
        picture("cell-settings-about");
        click("nav-home");
        page("home");
    }

    void guide() {
        click("app-settings");
        page("settings");
        click("set-guide");
        page("guide");
        click("nav-home");
        click("help");
        click("guide-open");
        page("guide");
        for (var size : new String[][] { SIZES[0], SIZES[1] }) {
            resize(size);
            picture("cell-guide-list-" + size[0]);
        }
        for (var topic : new String[] { "padlock", "site", "exchange" }) {
            click("guide-" + topic);
            for (var size : new String[][] { SIZES[0], SIZES[1] }) {
                resize(size);
                picture("cell-guide-" + topic + "-" + size[0]);
            }
            click("nav-back");
        }
        resize(SIZES[2]);
        click("guide-text");
        click("guide-go");
        page("messages");
        expect("the guide's button opens Messages", () -> ((CellScreen) mc().screen).pageName().equals("messages"));
        click("nav-back");
        expect("back returns to the topic", () -> ((CellScreen) mc().screen).pageName().equals("guide")
                && find("guide-go") != null);
        click("nav-back");
        expect("back returns to the list", () -> find("guide-signal") != null);
        click("nav-home");
    }

    static dev.trunkline.client.phone.CellScreen view() {
        return (CellScreen) mc().screen;
    }

    /** Run alone (-PcellOnly=dev4): confirming, installing, an app's full screen and pages which fill one in. */
    void platform() {
        then(1, "Home is where the phone is", () -> expect("no Approvals on the home screen",
                () -> find("app-approvals") == null));
        everySize("dev4-home");
        // Installing from a store, then the store's own app.
        browse("https://bank.craft/store", "Town Store");
        picture("dev4-store");
        sheetAtSizes("dev4-install-store", "trunkline:install?app=ca.craft", "offer-host", "offer-no");
        link("trunkline:install?app=ca.craft");
        await("the install sheet", 1200, () -> find("offer-host") != null);
        expect("the sheet names the store", () -> find("offer-from") != null);
        click("offer-yes");
        await("installed", () -> installed().contains("ca.craft"));
        browse("https://bank.craft/app", "The Bank");
        sheetAtSizes("dev4-install-own", "trunkline:install", "offer-host", "offer-no");
        link("trunkline:install");
        await("the install sheet", 1200, () -> find("offer-host") != null);
        click("offer-yes");
        await("installed", () -> installed().contains("bank.craft"));
        click("nav-home");
        page("home");
        everySize("dev4-home-apps");

        // Full screen, its strip and the page menu behind it.
        then(10, "open the app", () -> {
            var target = find("webapp-" + appId("bank.craft"));
            check(target != null, "the app's tile is on the home screen");
            if (target == null) return;
            point(target.x() + target.width() / 2.0, target.y() + target.height() / 2.0);
            mouse(GLFW.GLFW_PRESS);
            mouse(GLFW.GLFW_RELEASE);
        });
        page("web");
        await("the app's page", 1200, () -> view().view().web().title().equals("The Bank")
                && !view().view().web().app().isEmpty() && !view().view().web().loading());
        everySize("dev4-app");
        for (var size : SIZES) {
            resize(size);
            click("app-strip");
            await("the sheet", () -> mc().screen instanceof CellScreen s && s.sheetOpen());
            picture("dev4-app-strip-sheet-" + size[0]);
            press(GLFW.GLFW_KEY_ESCAPE);
        }
        resize(SIZES[2]);

        // Pages which fill in the phone's own screens. Nothing is sent.
        link("tel:5550123");
        page("phone");
        everySize("dev4-link-call");
        backToApp();
        link("sms:5550123?body=Please%20hold%20my%20order%201187%20until%20Friday.");
        page("compose");
        everySize("dev4-link-text");
        backToApp();
        link("trunkline:contact?number=5550123&name=Town%20Bank%20counter");
        page("edit");
        everySize("dev4-link-contact");
        backToApp();

        confirmSheet("1", "dev4-confirm-short", false);
        confirmSheet("2", "dev4-confirm-long", false);
        click("nav-home");
        page("home");
        click("app-settings");
        page("settings");
        click("set-pin");
        page("pin");
        write("pin-new", "4821");
        click("pin-next");
        write("pin-again", "4821");
        click("pin-save");
        await("the PIN is set", 600, () -> view().view().confirm().pin());
        browse("https://bank.craft/app", "The Bank");
        confirmSheet("3", "dev4-confirm-pin", true);
    }

    /** Run alone (-PcellOnly=rough): a sent form, a failed install and an installed app's reload. */
    void rough() {
        browse("https://bank.craft/note", "Note");
        write("f0-0-box", "iron");
        picture("rough-typed");
        click("f0-1");
        await("pinned", () -> pageSays("Pinned.") && !view().view().web().loading());
        then(10, "the box", () -> check("".equals(box("f0-0")), "the box is empty after sending: " + box("f0-0")));
        picture("rough-sent");
        write("f0-0-box", "kept");
        link("trunkline:install?app=town.craft");
        await("the failed install is said on the page", 1200,
                () -> mc().screen instanceof CellScreen s && s.toastText().contains("could not be reached"));
        then(10, "still on the web page", () -> check("kept".equals(box("f0-0")),
                "what is typed stays: " + box("f0-0")));
        picture("rough-install-failed");
        browse("https://bank.craft/app", "The Bank");
        link("trunkline:install");
        await("the install sheet", 1200, () -> find("offer-host") != null);
        click("offer-yes");
        await("installed", () -> installed().contains("bank.craft"));
        click("nav-home");
        page("home");
        then(10, "open the app", () -> {
            var target = find("webapp-" + appId("bank.craft"));
            check(target != null, "the app's tile is on the home screen");
            if (target == null) return;
            point(target.x() + target.width() / 2.0, target.y() + target.height() / 2.0);
            mouse(GLFW.GLFW_PRESS);
            mouse(GLFW.GLFW_RELEASE);
        });
        page("web");
        await("the app", 1200, () -> !view().view().web().app().isEmpty() && !view().view().web().loading());
        link("https://bank.craft/note");
        await("the note page in the app", 1200, () -> pageSays("Visit 2") && !view().view().web().app().isEmpty());
        everySize("rough-app");
        click("web-reload");
        await("the reload", 1200, () -> pageSays("Visit 3") && !view().view().web().app().isEmpty());
        picture("rough-app-reloaded");
    }

    private boolean pageSays(String text) {
        return view().view().web().blocks().stream().flatMap(b -> b.spans().stream())
                .anyMatch(s -> s.text().contains(text));
    }

    private void browse(String url, String title) {
        then(5, "open " + url, () -> {
            mc().setScreen(null);
        });
        useItem();
        click("nav-home");
        click("app-web");
        page("web");
        then(10, "go to " + url, () -> view().offerSetup(url));
        await("the page " + title, 1200, () -> view().view().web().title().equals(title)
                && !view().view().web().loading() && view().view().web().secure());
    }

    private void link(String url) {
        then(10, "follow " + url, () -> view().offerSetup(url));
    }

    private void backToApp() {
        click("nav-back");
        then(10, "discard what was filled in, if asked", () -> {
            if (!(mc().screen instanceof CellScreen s) || !s.sheetOpen()) return;
            var yes = find("sheet-yes");
            if (yes == null) return;
            point(yes.x() + yes.width() / 2.0, yes.y() + yes.height() / 2.0);
            mouse(GLFW.GLFW_PRESS);
            mouse(GLFW.GLFW_RELEASE);
        });
        page("web");
    }

    private void confirmSheet(String number, String name, boolean pin) {
        link("trunkline:confirm?id=" + "0".repeat(31) + number);
        page("confirm");
        await("the text", 1200, () -> find("confirm-text") != null);
        then(30, "the sheet", () -> {
        });
        everySize(name);
        for (var size : new String[][] { SIZES[0], SIZES[2] }) {
            resize(size);
            then(5, "scroll to the end", () -> {
                var text = find("confirm-text");
                if (text == null) return;
                point(text.x() + text.width() / 2.0, Math.max(text.y(), 0) + 20);
                for (int i = 0; i < 40; i++) {
                    call(mc().mouseHandler, "onScroll", new Class<?>[] { long.class, double.class, double.class },
                            mc().getWindow().getWindow(), 0.0, -1.0);
                }
            });
            then(30, "read", () -> {
            });
            picture(name + "-end-" + size[0]);
        }
        await("the hold button works", 400,
                () -> find("confirm-yes") instanceof dev.trunkline.client.ui.Widget w && w.enabled());
        if (pin) {
            // A sheet does not outlive a change of size: each size opens its own.
            for (var size : SIZES) {
                resize(size);
                hold();
                await("the PIN pad", () -> find("sheet-yes") != null);
                picture(name + "-pad-" + size[0]);
                click("sheet-no");
            }
            resize(SIZES[2]);
        }
        hold();
        if (pin) {
            await("the PIN pad", () -> find("sheet-yes") != null);
            write("pin", "4821");
            click("sheet-yes");
        }
        expect("confirmed, and back on the page", () -> mc().screen instanceof CellScreen s
                && s.pageName().equals("web"));
    }

    private void hold() {
        await("the hold button works", 400,
                () -> find("confirm-yes") instanceof dev.trunkline.client.ui.Widget w && w.enabled());
        then(5, "hold to confirm", () -> {
            var target = find("confirm-yes");
            point(target.x() + target.width() / 2.0, target.y() + target.height() / 2.0);
            mouse(GLFW.GLFW_PRESS);
        });
        then(40, "let go", () -> mouse(GLFW.GLFW_RELEASE));
    }

    /** A sheet does not outlive a change of size: it is opened anew at each, and closed again. */
    private void sheetAtSizes(String name, String url, String there, String close) {
        for (var size : SIZES) {
            resize(size);
            link(url);
            await("the sheet", 1200, () -> find(there) != null);
            picture(name + "-" + size[0]);
            click(close);
            then(20, "closed", () -> {
            });
        }
        resize(SIZES[2]);
    }

    java.util.List<String> installed() {
        var id = mc().player.getUUID();
        return onServer(() -> dev.trunkline.mod.cell.web.WebApps.get(mc().getSingleplayerServer())
                .view(mc().getSingleplayerServer().getPlayerList().getPlayer(id), mine, false).apps().stream()
                .map(a -> a.host()).toList());
    }

    String appId(String host) {
        var id = mc().player.getUUID();
        return onServer(() -> dev.trunkline.mod.cell.web.WebApps.get(mc().getSingleplayerServer())
                .view(mc().getSingleplayerServer().getPlayerList().getPlayer(id), mine, false).apps().stream()
                .filter(a -> a.host().equals(host)).map(a -> a.id()).findFirst().orElse(""));
    }

    /** Padlock and trusting an authority. */
    void secureSite() {
        click("app-web");
        page("web");
        write("url-box", "https://bank.craft/");
        press(GLFW.GLFW_KEY_ENTER);
        await("the bank's page", 1200, () -> view().view().web().title().equals("The Bank"));
        expect("an https page is secure", () -> view().view().web().secure() && find("padlock") != null);
        await("who vouches", 1200, () -> !view().view().web().vouchers().isEmpty());
        expect("no business name before the authority is trusted", () -> find("business") == null);
        picture("cell-web-padlock");
        click("padlock");
        await("the sheet", () -> find("trust-ca.craft") != null);
        picture("cell-web-padlock-sheet");
        click("trust-ca.craft");
        click("sheet-yes");
        await("trusted", () -> find("business") != null);
        expect("a trusted authority's name is shown", () -> asMe((s, p) -> s.trusted(p, mine)).contains("ca.craft"));
        picture("cell-web-business");
        everySize("cell-web-business");
        click("nav-home");
        click("app-settings");
        page("settings");
        click("set-trusted");
        page("trusted");
        picture("cell-settings-trusted");
        click("trusted-ca.craft");
        click("sheet-yes");
        expect("an authority can be removed", () -> asMe((s, p) -> s.trusted(p, mine)).isEmpty());
        click("nav-home");
        page("home");
    }

    /** Run alone (-PcellOnly=pin): the PIN, the home screen with a plan card and a toast, and Mail's box. */
    void pin() {
        click("app-settings");
        page("settings");
        click("set-pin");
        page("pin");
        write("pin-new", "4821");
        picture("cell-pin-new");
        click("pin-next");
        write("pin-again", "4821");
        click("pin-save");
        await("the PIN is set", 600, () -> view().view().confirm().pin());
        picture("cell-pin-set");
        click("nav-back");
        picture("cell-pin-settings");
        click("nav-home");
        page("home");
        plan();
        then(5, "close the router again", () -> onServer(() -> {
            var level = mc().getSingleplayerServer().overworld();
            NetworkService.current().engine().router(Positions.node(level, base.offset(0, 0, 4))).setRules(
                    new dev.trunkline.core.service.AccessRules(false, "https://bank.craft/",
                            List.of(dev.trunkline.core.addr.Cidr.parse(server + "/32"))));
            return null;
        }));
        await("the card", 1600, () -> find("sign-up") != null);
        then(5, "a toast", () -> view().toast(net.minecraft.network.chat.Component.literal("Saved"), true, null));
        then(5, "home with a toast", () -> shot("cell-home-plan-toast"));
        then(5, "open the router", () -> onServer(() -> {
            var level = mc().getSingleplayerServer().overworld();
            NetworkService.current().engine().router(Positions.node(level, base.offset(0, 0, 4)))
                    .setRules(dev.trunkline.core.service.AccessRules.OPEN);
            return null;
        }));
        await("the card goes", 1600, () -> view().view().portal().isEmpty());
        click("nav-home");
        page("home");
    }

    /** A router closed to people without a plan: what the phone says, and the way to the page which sells one. */
    void plan() {
        then(5, "close the router", () -> onServer(() -> {
            var level = mc().getSingleplayerServer().overworld();
            NetworkService.current().engine().router(Positions.node(level, base.offset(0, 0, 4))).setRules(
                    new dev.trunkline.core.service.AccessRules(false, "https://bank.craft/",
                            List.of(dev.trunkline.core.addr.Cidr.parse(server + "/32"))));
            return null;
        }));
        await("the phone learns of the plan", 1600, () -> !view().view().portal().isEmpty());
        await("the card", () -> find("sign-up") != null);
        picture("cell-plan-needed");
        then(5, "open the router", () -> onServer(() -> {
            var level = mc().getSingleplayerServer().overworld();
            NetworkService.current().engine().router(Positions.node(level, base.offset(0, 0, 4)))
                    .setRules(dev.trunkline.core.service.AccessRules.OPEN);
            return null;
        }));
        await("the card goes", 1600, () -> view().view().portal().isEmpty());
    }

    static String said(String key, Object... args) {
        return net.minecraft.network.chat.Component.translatable(key, args).getString();
    }

    /**
     * Who is shown as whom: a proved caller or sender by the contact's name, an unproved one by what is claimed
     * and never by that name. One goes through an exchange which signs, one straight to the phone.
     */
    void callers() {
        then(5, "Bob is a contact", () -> {
            var number = bobState().number();
            asMe((service, player) -> service.saveContact(player, mine,
                    new dev.trunkline.mod.cell.PhoneData.Contact(0, "Bob Miller", number, "")));
        });
        then(5, "close the phone", () -> {
            dev.trunkline.client.ui.Notices.clear();
            mc().setScreen(null);
        });
        then(5, "Bob writes through the exchange", () -> {
            var me = state_number();
            onServer(() -> {
                cells().send(bob, theirs, me, "It is really me");
                return null;
            });
        });
        await("a toast", () -> !dev.trunkline.client.ui.Notices.current().isEmpty());
        then(2, "proved sender", () -> {
            var title = dev.trunkline.client.ui.Notices.current().getFirst().title().getString();
            check(title.equals(said("gui.trunkline.cell.caller.verified", "Bob Miller")),
                    "a proved sender's toast shows the contact's name: " + title);
            dev.trunkline.client.ui.Notices.clear();
        });
        then(80, "Bob calls through the exchange", () -> onServer(() -> cells().dial(bob, theirs, state_number())));
        await("the banner", 1200, () -> PhoneClient.ringing() != null);
        then(2, "proved banner", () -> {
            var caller = PhoneClient.ringing().caller();
            check(caller.equals("\u2713 Bob Miller"), "a proved caller's banner shows the contact's name: " + caller);
        });
        picture("cell-banner-verified");
        useItem();
        page("call");
        await("ringing", 1200, () -> view().view().call().state().equals("ringing_in"));
        then(40, "the check", () -> {
        });
        expect("a signed call is verified", () -> state().call() != null && find("decline") != null);
        picture("cell-caller-verified");
        click("decline");
        await("call over", 600, () -> state().call() == null || !state().call().state().equals("ringing_in"));
        click("nav-home");
        page("home");
        await("Bob is free again", 600, () -> bobState().call() == null
                || List.of("ended", "idle").contains(bobState().call().state()));
        then(5, "close the phone", () -> mc().setScreen(null));
        then(100, "Bob calls the address itself", () -> {
            var address = asMe((s, p) -> s.state(p, mine).address().replaceFirst("/.*", ""));
            onServer(() -> cells().dial(bob, theirs, "ip:" + address));
        });
        await("the banner", 1200, () -> PhoneClient.ringing() != null);
        then(2, "unproved banner", () -> {
            var caller = PhoneClient.ringing().caller();
            check(caller.startsWith("Unverified: claims to be ") && !caller.contains("Bob"),
                    "an unproven caller's banner says what is claimed, never the contact's name: " + caller);
        });
        picture("cell-banner-unverified");
        useItem();
        page("call");
        await("ringing", 1200, () -> view().view().call().state().equals("ringing_in"));
        then(60, "no proof comes", () -> {
        });
        picture("cell-caller-unverified");
        click("decline");
        await("call over", 600, () -> state().call() == null || !state().call().state().equals("ringing_in"));
        click("nav-home");
        page("home");
    }

    /** The line under the dots of the PIN pad on screen. */
    static String padSays() {
        try {
            var pad = find("pin");
            if (pad == null) return "";
            var said = pad.getClass().getDeclaredMethod("said");
            said.setAccessible(true);
            return ((net.minecraft.network.chat.Component) said.invoke(pad)).getString();
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    static String text(String id) {
        return find(id) instanceof dev.trunkline.client.ui.Txt txt ? txt.text().getString() : "";
    }

    void putAway() {
        press(GLFW.GLFW_KEY_ESCAPE);
        await("put away", () -> mc().screen == null);
    }

    CellScreen cellScreen() {
        return (CellScreen) mc().screen;
    }

    /** Puts another item in the hand, or the first phone back. */
    void swapPhones() {
        onPlayer(10, "swap phones", player -> {
            var inventory = player.getInventory();
            var held = inventory.getItem(inventory.selected);
            inventory.setItem(inventory.selected, inventory.getItem(20));
            inventory.setItem(20, held);
        });
    }

    Object loadedPage;

    void resume() {
        then(20, "Bob sends a text", () -> onServer(() -> cells().send(bob, theirs, state_number(),
                "Bring torches")));
        await("the text arrives", () -> !asMe((s, p) -> s.messages(p, mine)).isEmpty());
        // Half-written text.
        click("app-messages");
        page("messages");
        tap("open a text", () -> "text-" + cellScreen().view().texts().getFirst().key());
        page("text");
        click("reply");
        page("compose");
        write("text", "half written");
        putAway();
        useItem();
        page("compose");
        expect("a half-written text survives putting the phone away", () -> "half written".equals(box("text")));
        click("nav-home");
        click("sheet-yes");

        // Two phones.
        onPlayer(5, "a second phone", player -> player.getInventory().setItem(20, new ItemStack(ModContent.CELLPHONE)));
        then(5, "a contact", () -> {
            var number = bobState().number();
            asMe((service, player) -> service.saveContact(player, mine,
                    new dev.trunkline.mod.cell.PhoneData.Contact(0, "Bob Miller", number, "")));
        });
        contactsPage();
        putAway();
        swapPhones();
        useItem();
        expect("another phone has its own place", () -> cellScreen().pageName().equals("home")
                && !cellScreen().view().phone().equals(mine.toString()));
        click("app-settings");
        page("settings");
        putAway();
        swapPhones();
        useItem();
        page("contacts");
        expect("the first phone is where it was left", () -> cellScreen().view().phone().equals(mine.toString()));

        // A contact deleted in the meantime.
        then(3, "open a contact", () -> {
            var id = cellScreen().view().contacts().getFirst().id();
            var target = find("contact-" + id);
            point(target.x() + 20, target.y() + 8);
            mouse(GLFW.GLFW_PRESS);
            mouse(GLFW.GLFW_RELEASE);
        });
        page("edit");
        putAway();
        then(5, "delete it", () -> asMe((service, player) -> {
            service.deleteContact(player, mine, service.contacts(player, mine).getFirst().id());
            return null;
        }));
        useItem();
        page("contacts");
        expect("a deleted contact falls back to the list", () -> cellScreen().pageName().equals("contacts"));
        click("nav-home");

        // A password is not kept, the rest of the form is.
        click("app-settings");
        click("set-number");
        click("manual");
        page("manual");
        write("account", "kept");
        write("password", "secret");
        putAway();
        useItem();
        page("manual");
        expect("a password field comes back empty", () -> "".equals(box("password")) && "kept".equals(box("account")));
        click("nav-home");
        click("sheet-yes");

        // A web page and how far down it was, without loading it again. A small window makes the page scroll.
        click("app-web");
        page("web");
        click("url-box");
        then(2, "erase the old address", () -> {
            key(GLFW.GLFW_KEY_END);
            for (int i = 0; i < 80; i++) key(GLFW.GLFW_KEY_BACKSPACE);
        });
        then(2, "address", () -> server.codePoints().forEach(c -> call(mc().keyboardHandler, "charTyped",
                new Class<?>[] { long.class, int.class, int.class }, mc().getWindow().getWindow(), c, 0)));
        press(GLFW.GLFW_KEY_ENTER);
        await("the page again", () -> cellScreen().view().web().title().equals("Town news")
                && !cellScreen().view().web().loading());
        resize(new String[] { "small", "480", "360", "2" });
        then(5, "scroll down", () -> mc().screen.mouseScrolled(mc().getWindow().getGuiScaledWidth() / 2.0,
                mc().getWindow().getGuiScaledHeight() / 2.0, 0, -3));
        then(20, "note the page", () -> {
            scrolledTo = scrollOffset();
            loadedPage = asMe((service, player) -> service.web(player, mine).page());
        });
        expect("the web page scrolls", () -> scrolledTo > 0);
        putAway();
        useItem();
        page("web");
        await("the page is back", () -> cellScreen().view().web().title().equals("Town news"));
        then(20, "settle", () -> {
        });
        expect("the web page and scroll position survive", () -> Math.abs(scrollOffset() - scrolledTo) < 1);
        expect("without loading the page again",
                () -> asMe((service, player) -> service.web(player, mine).page()) == loadedPage);
        resize(SIZES[2]);
        click("nav-home");
    }

    double scrolledTo;

    /** How far down the page on screen is. */
    static double scrollOffset() {
        if (!(find("body") instanceof io.wispforest.owo.ui.container.ScrollContainer<?> area)) return -1;
        try {
            var field = io.wispforest.owo.ui.container.ScrollContainer.class.getDeclaredField("scrollOffset");
            field.setAccessible(true);
            return field.getDouble(area);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    void bobWrites(String text) {
        then(45, "Bob writes: " + text, () -> onServer(() -> {
            cells().send(bob, theirs, cells().messages(bob, theirs).getFirst().peer(), text);
            return null;
        }));
    }

    void toasts() {
        then(1, "a clear screen", () -> dev.trunkline.client.ui.Notices.clear());
        // The deleted-contact check above took Bob out of the contacts.
        then(2, "Bob is a contact again", () -> {
            // Asked first: one call to the server thread cannot make another from inside it.
            var number = bobState().number();
            asMe((service, player) -> service.saveContact(player, mine,
                    new dev.trunkline.mod.cell.PhoneData.Contact(0, "Bob Miller", number, "")));
        });
        bobWrites("Are you there?");
        bobWrites("The door of the mine is shut, bring the key and a few torches please.");
        await("one toast for one sender", () -> dev.trunkline.client.ui.Notices.current().size() == 1
                && dev.trunkline.client.ui.Notices.current().getFirst().body().getString().startsWith("The door"));
        then(8, "name", () -> {
            var title = dev.trunkline.client.ui.Notices.current().getFirst().title().getString();
            check(title.equals(said("gui.trunkline.cell.toast.claims", bobState().number()))
                    && !title.contains("Bob"), "an unproven sender's toast says what is claimed, never the contact's "
                    + "name: " + title);
        });
        picture("cell-toast-phone");
        then(5, "click the toast", () -> {
            var screen = screenArea();
            point(screen.x() + screen.width() / 2.0, screen.y() + 32);
            mouse(GLFW.GLFW_PRESS);
            mouse(GLFW.GLFW_RELEASE);
        });
        page("messages");
        expect("the toast opens the texts", () -> dev.trunkline.client.ui.Notices.current().isEmpty());
        click("nav-home");
        then(5, "close the phone", () -> mc().setScreen(null));
        bobWrites("Over here!");
        await("a toast over the game", () -> !dev.trunkline.client.ui.Notices.current().isEmpty());
        picture("cell-toast-game");
        then(5, "Bob calls", () -> onServer(() -> cells().dial(bob, theirs, state_number())));
        await("the banner", () -> PhoneClient.ringing() != null);
        then(2, "banner name", () -> {
            var caller = PhoneClient.ringing().caller();
            check(caller.equals("Unverified: claims to be " + bobState().number()) && !caller.contains("Bob"),
                    "an unproven caller's banner says what is claimed, never the contact's name: " + caller);
        });
        bobWrites("Pick up!");
        picture("cell-toast-banner");
        useItem();
        page("call");
        bobWrites("Please answer");
        await("a toast in the phone", () -> !dev.trunkline.client.ui.Notices.current().isEmpty());
        picture("cell-toast-ringing");
        click("decline");
        await("call over", 600, () -> state().call() == null || !state().call().state().equals("ringing_in"));
        click("nav-home");
    }

    io.wispforest.owo.ui.core.Component screenArea() {
        return ((PhoneShell) mc().screen).rootComponent().children().getFirst();
    }

    void sizes() {
        everySize("cell-size-home");
        click("app-phone");
        everySize("cell-size-keypad");
        click("nav-home");
        click("app-messages");
        page("messages");
        everySize("cell-size-texts");
        tap("open a text", () -> "text-" + cellScreen().view().texts().getFirst().key());
        page("text");
        everySize("cell-size-text");
        click("nav-home");
        click("app-settings");
        click("set-contacts");
        page("contacts");
        everySize("cell-size-contacts");
        click("add");
        everySize("cell-size-edit");
        click("nav-home");
        click("app-web");
        everySize("cell-size-web");
        then(5, "close", () -> mc().setScreen(null));
    }

    /** Clicks a component whose id is only known when the step runs. */
    void tap(String what, Supplier<String> id) {
        then(5, "find " + what, () -> {
        });
        then(2, what, () -> {
            var target = find(id.get());
            if (target == null) {
                check(false, "not on screen: " + what + " " + describe());
                return;
            }
            for (var parent = target.parent(); parent != null; parent = parent.parent()) {
                if (parent instanceof io.wispforest.owo.ui.container.ScrollContainer<?> area) {
                    if (target.y() < area.y() || target.y() + target.height() > area.y() + area.height()) {
                        area.scrollTo(target);
                    }
                    break;
                }
            }
        });
        then(8, "click " + what, () -> {
            var target = find(id.get());
            if (target == null) return;
            point(target.x() + Math.min(20, target.width() / 2), target.y() + target.height() / 2.0);
            mouse(GLFW.GLFW_PRESS);
            mouse(GLFW.GLFW_RELEASE);
        });
    }

    void deskPhone() {
        then(100, "walk to the desk phone", () -> server(player -> {
            player.getInventory().clearContent();
            stand(player, desk.offset(0, 0, -2), desk);
            PhoneScreens.of(player.server).openDesk(player, desk);
        }));
        await("the desk phone", () -> mc().screen instanceof DeskPhoneScreen);
        picture("desk-keypad-unnumbered");
        click("tab-setup");
        click("edit-number");
        page("setup-form");
        write("cfg-number", "300");
        write("cfg-exchange", "");
        then(2, "exchange", () -> server.codePoints().forEach(c -> call(mc().keyboardHandler, "charTyped",
                new Class<?>[] { long.class, int.class, int.class }, mc().getWindow().getWindow(), c, 0)));
        picture("desk-setup-form");
        click("save");
        page("setup");
        expect("the desk phone has its number", () -> ((DeskPhoneScreen) mc().screen).view().number().equals("300"));
        picture("desk-setup");
        click("remove-number");
        click("sheet-yes");
        await("unnumbered again", () -> ((DeskPhoneScreen) mc().screen).view().number().isEmpty());
        write("signup-exchange", "");
        then(2, "exchange", () -> server.codePoints().forEach(c -> call(mc().keyboardHandler, "charTyped",
                new Class<?>[] { long.class, int.class, int.class }, mc().getWindow().getWindow(), c, 0)));
        picture("desk-get-number");
        click("get-number");
        expect("Get a number works on the desk phone too",
                () -> !((DeskPhoneScreen) mc().screen).view().number().isEmpty()
                        && ((DeskPhoneScreen) mc().screen).view().registered());
        click("tab-keypad");
        click("number-box");
        then(2, "Bob's number", () -> bobState().number().codePoints().forEach(c -> call(mc().keyboardHandler,
                "charTyped", new Class<?>[] { long.class, int.class, int.class }, mc().getWindow().getWindow(), c, 0)));
        press(GLFW.GLFW_KEY_ENTER);
        page("call");
        await("ringing at Bob", () -> bobState().call() != null && bobState().call().state().equals("ringing_in"));
        then(5, "Bob answers", () -> onServer(() -> cells().answer(bob, theirs, cells().state(bob, theirs).call()
                .callId())));
        await("active", () -> ((DeskPhoneScreen) mc().screen).view().call().state().equals("active"));
        picture("desk-call-active");
        click("hangup");
        expect("the desk call ends", () -> !((DeskPhoneScreen) mc().screen).view().call().state().equals("active"));
        await("over", 600, () -> mc().screen instanceof DeskPhoneScreen s && !s.pageName().equals("call")
                || mc().screen instanceof DeskPhoneScreen e && e.view().call().state().equals("ended"));
        then(80, "settle", () -> {
        });
        then(2, "Bob calls the desk", () -> onServer(() -> cells().dial(bob, theirs, "ip:" + PhoneScreens.of(mc().getSingleplayerServer()).currentDesk(mc().getSingleplayerServer().getPlayerList().getPlayer(mc().player.getUUID())).address())));
        page("call");
        await("ringing", () -> ((DeskPhoneScreen) mc().screen).view().call().state().equals("ringing_in"));
        picture("desk-call-incoming");
        click("answer");
        expect("answering on the desk phone", () -> ((DeskPhoneScreen) mc().screen).view().call().state()
                .equals("active") && ((DeskPhoneScreen) mc().screen).view().call().consented());
        click("hangup");
        then(100, "settle", () -> {
        });
        click("tab-recents");
        picture("desk-recents");
        for (var size : SIZES) {
            resize(size);
            picture("desk-size-recents-" + size[0]);
        }
        click("tab-keypad");
        everySize("desk-size-keypad");
    }
}
