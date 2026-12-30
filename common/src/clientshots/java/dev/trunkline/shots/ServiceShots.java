package dev.trunkline.shots;

import dev.trunkline.client.screen.ServiceGui;
import dev.trunkline.core.json.Json;
import dev.trunkline.core.registry.RootRegistry;
import dev.trunkline.core.security.Crypto;
import dev.trunkline.mod.ModContent;
import dev.trunkline.mod.block.DeviceBlockEntity;
import dev.trunkline.mod.block.NetworkBlock;
import dev.trunkline.mod.net.NetworkService;
import dev.trunkline.mod.net.Positions;
import io.wispforest.owo.ui.core.Component;
import java.io.File;
import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Difficulty;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Development tool, never shipped. With {@code -Dtrunkline.services=DIR} it clicks and types through the registry,
 * rack and analyzer screens in a real client, checks the effect on the server, takes screenshots at several window
 * sizes, writes the results to DIR and quits. The window is hidden.
 */
public final class ServiceShots {
    private static final Logger LOG = LoggerFactory.getLogger("trunkline-services");
    /** Name, framebuffer width and height, GUI scale. */
    private static final String[][] SIZES = { { "720p-scale2", "1280", "720", "2" },
            { "720p-scale3", "1280", "720", "3" }, { "320x240", "1280", "960", "4" } };

    private record Step(int delay, BooleanSupplier ready, Runnable action, String what) {
    }

    private final ArrayDeque<Step> steps = new ArrayDeque<>();
    private final List<String> results = new ArrayList<>();
    private File directory;
    private int waited;
    private boolean started;
    private int checks;
    private int failures;
    private BlockPos registry;
    private BlockPos rack;
    private BlockPos good;
    private BlockPos bad;
    private BlockPos lonely;
    private BlockPos second;

    void install() {
        var target = System.getProperty("trunkline.services");
        if (target == null) return;
        directory = new File(target);
        directory.mkdirs();
        Harness.onTick(this::tick);
    }

    private static Minecraft mc() {
        return Minecraft.getInstance();
    }

    private void tick(Minecraft client) {
        if (!started) {
            if (!(client.screen instanceof TitleScreen) || client.getOverlay() != null) return;
            started = true;
            GLFW.glfwHideWindow(client.getWindow().getWindow());
            client.options.pauseOnLostFocus = false;
            client.getTutorial().setStep(net.minecraft.client.tutorial.TutorialSteps.NONE);
            var settings = new LevelSettings("trunkline-services-" + System.currentTimeMillis(), GameType.CREATIVE,
                    false, Difficulty.PEACEFUL, false, new GameRules(), WorldDataConfiguration.DEFAULT);
            client.createWorldOpenFlows().createFreshLevel(settings.levelName(), settings,
                    new WorldOptions(1L, false, false), registries -> registries
                            .registryOrThrow(Registries.WORLD_PRESET).getHolderOrThrow(WorldPresets.FLAT).value()
                            .createWorldDimensions(), client.screen);
            script();
            return;
        }
        client.setWindowActive(true);
        if (client.player == null || client.level == null || client.getSingleplayerServer() == null) return;
        var step = steps.peek();
        if (step == null || ++waited < step.delay) return;
        if (!step.ready.getAsBoolean()) {
            if (waited > 400) {
                check(false, "never ready: " + step.what);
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

    // ---- steps and input ----

    private void then(int delay, String what, Runnable action) {
        steps.add(new Step(delay, () -> true, action, what));
    }

    private void await(String what, BooleanSupplier condition) {
        steps.add(new Step(2, condition, () -> {
        }, what));
    }

    private void check(boolean ok, String what) {
        checks++;
        if (!ok) failures++;
        results.add((ok ? "PASS " : "FAIL ") + what);
        LOG.info("{} {}", ok ? "PASS" : "FAIL", what);
    }

    private void expect(String what, BooleanSupplier condition) {
        steps.add(new Step(4, () -> waited > 100 || condition.getAsBoolean(),
                () -> check(condition.getAsBoolean(), what), what));
    }

    private static <T> T onServer(Supplier<T> action) {
        return mc().getSingleplayerServer().submit(action).join();
    }

    private static void server(Consumer<ServerPlayer> action) {
        var id = mc().player.getUUID();
        onServer(() -> {
            action.accept(mc().getSingleplayerServer().getPlayerList().getPlayer(id));
            return null;
        });
    }

    private static ServiceGui<?> screen() {
        return mc().screen instanceof ServiceGui<?> screen ? screen : null;
    }

    private static Component find(String id) {
        return screen() == null ? null : screen().find(id);
    }

    private static void call(Object target, String name, Class<?>[] types, Object... args) {
        try {
            Method method = target.getClass().getDeclaredMethod(name, types);
            method.setAccessible(true);
            method.invoke(target, args);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void point(double x, double y) {
        var window = mc().getWindow();
        call(mc().mouseHandler, "onMove", new Class<?>[] { long.class, double.class, double.class },
                window.getWindow(), x * window.getScreenWidth() / window.getGuiScaledWidth(),
                y * window.getScreenHeight() / window.getGuiScaledHeight());
    }

    private static void mouse(int action) {
        call(mc().mouseHandler, "onPress", new Class<?>[] { long.class, int.class, int.class, int.class },
                mc().getWindow().getWindow(), 0, action, 0);
    }

    private static void key(int key) {
        for (int action : new int[] { GLFW.GLFW_PRESS, GLFW.GLFW_RELEASE }) {
            mc().keyboardHandler.keyPress(mc().getWindow().getWindow(), key, GLFW.glfwGetKeyScancode(key), action, 0);
        }
    }

    private void press(int key) {
        then(2, "key " + key, () -> key(key));
    }

    private void click(String id) {
        await(id, () -> find(id) != null);
        then(3, "scroll to " + id, () -> {
            var target = find(id);
            for (var parent = target.parent(); parent != null; parent = parent.parent()) {
                if (parent instanceof io.wispforest.owo.ui.container.ScrollContainer<?> area) {
                    if (target.y() < area.y() || target.y() + target.height() > area.y() + area.height()) {
                        area.scrollTo(target);
                    }
                    break;
                }
            }
        });
        then(12, "click " + id, () -> {
            var target = find(id);
            point(target.x() + target.width() / 2.0, target.y() + target.height() / 2.0);
            mouse(GLFW.GLFW_PRESS);
            mouse(GLFW.GLFW_RELEASE);
        });
    }

    private void type(String text) {
        then(2, "type " + text, () -> text.codePoints().forEach(c -> call(mc().keyboardHandler, "charTyped",
                new Class<?>[] { long.class, int.class, int.class }, mc().getWindow().getWindow(), c, 0)));
    }

    private void write(String id, String text) {
        click(id);
        press(GLFW.GLFW_KEY_END);
        then(1, "erase", () -> {
            for (int i = 0; i < 70; i++) key(GLFW.GLFW_KEY_BACKSPACE);
        });
        type(text);
    }

    private void tabTo(String id) {
        steps.add(new Step(2, () -> {
            var target = find(id);
            if (target == null) return false;
            if (screen().rootComponent().focusHandler().focused() == target) return true;
            key(GLFW.GLFW_KEY_TAB);
            return false;
        }, () -> {
        }, "Tab to " + id));
    }

    private void size(String[] size) {
        then(5, "size " + size[0], () -> {
            mc().setScreen(null);
            var window = mc().getWindow();
            double ratio = window.getScreenWidth() == 0 ? 1 : (double) window.getWidth() / window.getScreenWidth();
            GLFW.glfwSetWindowSize(window.getWindow(), (int) (Integer.parseInt(size[1]) / ratio),
                    (int) (Integer.parseInt(size[2]) / ratio));
            mc().options.guiScale().set(Integer.parseInt(size[3]));
            mc().resizeDisplay();
        });
        then(10, "size applied", () -> mc().resizeDisplay());
    }

    private void shot(String name) {
        then(2, "pointer away", () -> point(0, 0));
        then(14, "shot " + name, () -> {
            try (var image = Screenshot.takeScreenshot(mc().getMainRenderTarget())) {
                image.writeToFile(new File(directory, name + ".png"));
            } catch (IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        });
    }

    // ---- the world ----

    private static void place(ServerPlayer player, BlockPos pos, Block block) {
        var level = player.serverLevel();
        level.setBlockAndUpdate(pos, block.defaultBlockState());
        if (level.getBlockEntity(pos) instanceof DeviceBlockEntity entity) entity.setOwner(player.getUUID());
        if (block instanceof NetworkBlock network) {
            NetworkService.current().blockPlaced(level, pos, network, player.getUUID());
        }
    }

    private static void register(String name, String player, String address) {
        var engine = NetworkService.current().engine();
        var keys = Crypto.ed25519KeyPair();
        engine.locked(() -> {
            var registry = engine.registry();
            var session = new RootRegistry.Session();
            session.identify("shots-" + name, player);
            for (var op : new String[] { "register", "set-records" }) {
                if (op.equals("set-records") && address.isEmpty()) break;
                var nonce = (String) registry.handle(session, Map.of("op", "nonce"), engine.now()).get("nonce");
                var body = op.equals("register") ? "{}" : Json.write(Map.of("serial", 1L, "records",
                        List.of(Map.of("n", name, "t", "A", "a", address))));
                var message = ("trunkline-registry-v1\n" + op + "\n" + name + "\n" + nonce + "\n" + body)
                        .getBytes(StandardCharsets.UTF_8);
                registry.handle(session, Map.of("op", op, "domain", name, "nonce", nonce,
                        "pub", Crypto.toHex(keys.publicKey()), "body", body,
                        "sig", Crypto.toHex(Crypto.ed25519Sign(keys.privateSeed(), message))), engine.now());
            }
            return null;
        });
    }

    private void build(ServerPlayer player) {
        var base = player.blockPosition();
        for (var rule : List.of("doDaylightCycle false", "doWeatherCycle false", "doMobSpawning false")) {
            player.server.getCommands().performPrefixedCommand(player.server.createCommandSourceStack(),
                    "gamerule " + rule);
        }
        // Everything in one chunk, so that the rack has something to keep running.
        var corner = new BlockPos((base.getX() >> 4) * 16 + 2, base.getY(), (base.getZ() >> 4) * 16 + 4);
        var router = corner.offset(2, 0, 0);
        place(player, router, ModContent.ROUTER);
        for (int x = 1; x <= 4; x++) place(player, router.offset(x, 0, 0), ModContent.COPPER_CABLE);
        good = router.offset(1, 0, 1);
        place(player, good, ModContent.NETWORK_INTERFACE);
        place(player, router.offset(2, 0, 1), ModContent.NETWORK_INTERFACE);
        registry = router.offset(5, 0, 0);
        place(player, registry, ModContent.REGISTRY_NODE);
        place(player, router.offset(3, 0, 1), ModContent.ACCESS_POINT);
        rack = corner.offset(1, 0, 3);
        place(player, rack, ModContent.SERVER_RACK);
        NetworkService.current().racks().add(Positions.node(player.level(), rack), player.getUUID());
        bad = corner.offset(5, 0, 3);
        place(player, bad, ModContent.NETWORK_INTERFACE);
        lonely = corner.offset(8, 0, 6);
        place(player, lonely, ModContent.REGISTRY_NODE);
        // A second rack in the chunk, somebody else's: refused, and read-only for this player.
        second = corner.offset(3, 0, 5);
        player.serverLevel().setBlockAndUpdate(second, ModContent.SERVER_RACK.defaultBlockState());
        NetworkService.current().racks().add(Positions.node(player.level(), second), java.util.UUID.randomUUID());
        player.getAbilities().flying = true;
        player.onUpdateAbilities();
    }

    private void plug(ServerPlayer player) {
        var service = NetworkService.current();
        var engine = service.engine();
        engine.attachNic(1, "eth0", Positions.node(player.level(), good));
        engine.host(1).start();
        var me = player.getUUID().toString();
        register("acme.craft", me, "10.0.1.2");
        register("a-rather-long-shop-name.craft", me, "");
        register("rival.craft", "someone", "10.0.2.9");
        service.changeSettings(Positions.node(player.level(), good.offset(2, 0, 0)), Map.of("ssid", "Home Wi-Fi"));
    }

    private static void stand(ServerPlayer player, BlockPos pos) {
        player.teleportTo(player.serverLevel(), pos.getX() + 0.5, pos.getY() + 1, pos.getZ() - 1.5, 0, 30);
    }

    private void open(Supplier<BlockPos> at) {
        then(2, "close", () -> mc().setScreen(null));
        then(10, "open", () -> server(player -> {
            stand(player, at.get());
            NetworkService.current().openDevice(player, at.get());
        }));
        await("a screen", () -> screen() != null);
    }

    private void analyse(Supplier<BlockPos> at) {
        then(2, "close", () -> mc().setScreen(null));
        then(10, "analyse", () -> server(player -> {
            var pos = at.get();
            stand(player, pos);
            var stack = new ItemStack(ModContent.NETWORK_ANALYZER);
            player.setItemInHand(InteractionHand.MAIN_HAND, stack);
            stack.useOn(new UseOnContext(player, InteractionHand.MAIN_HAND,
                    new BlockHitResult(Vec3.atCenterOf(pos), Direction.UP, pos, false)));
        }));
        await("a report", () -> screen() != null);
    }

    private void operator(boolean on) {
        then(2, "operator " + on, () -> server(player -> {
            var list = player.server.getPlayerList();
            if (on) {
                list.getOps().add(new net.minecraft.server.players.ServerOpListEntry(player.getGameProfile(), 2, false));
            } else {
                list.getOps().remove(player.getGameProfile());
            }
            list.sendPlayerPermissionLevel(player);
        }));
    }

    private boolean has(String name) {
        return onServer(() -> NetworkService.current().engine().registry().owner(name) != null);
    }

    private boolean rackOn() {
        return onServer(() -> NetworkService.current().racks()
                .get(Positions.node(mc().getSingleplayerServer().overworld(), rack)).enabled());
    }

    // ---- the flows ----

    private void script() {
        then(60, "build", () -> server(this::build));
        size(SIZES[0]);
        then(30, "plug", () -> server(this::plug));
        then(100, "addresses", () -> {
        });
        flows();
        for (var size : SIZES) shots(size);
        then(10, "finish", () -> {
            results.add("Screen checks: " + checks + " run, " + failures + " failed");
            try {
                Files.write(new File(directory, "services-results.txt").toPath(), results);
            } catch (IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
            LOG.info("Screen checks: {} run, {} failed", checks, failures);
            mc().stop();
        });
    }

    private void flows() {
        open(() -> registry);
        write("lookup", "acme");
        expect("the typed name is looked up", () -> find("found-acme.craft") != null && find("use-acme.net") != null);
        then(2, "register elsewhere", () -> server(player -> register("acme.net", "someone", "")));
        expect("a live update shows the name taken", () -> find("use-acme.net") == null && find("found-acme.net") != null);
        type("x");
        expect("the typed text and focus survived the update", () -> find("found-acmex.craft") != null);
        write("lookup", "shop");
        click("use-shop.craft");
        expect("Register opens the steps", () -> screen().page().equals("howto") && find("copy-step3") != null);
        click("copy-step3");
        expect("copy puts the command on the clipboard", () -> mc().keyboardHandler.getClipboard()
                .equals("domain register shop.craft"));

        click("nav-mine");
        expect("only own names are listed", () -> find("manage-acme.craft") != null
                && find("manage-rival.craft") == null && find("delete-acme.craft") == null);
        click("manage-acme.craft");
        click("copy-renew");
        expect("the renew command is copied", () -> mc().keyboardHandler.getClipboard()
                .equals("domain renew acme.craft"));
        press(GLFW.GLFW_KEY_ESCAPE);
        expect("Esc closes the dialog, not the screen", () -> screen() != null && screen().dialog() == null);

        click("nav-settings");
        click("password-edit");
        write("field-password", "hunter22");
        press(GLFW.GLFW_KEY_ENTER);
        expect("Enter saves the password", () -> onServer(() -> NetworkService.current().engine()
                .hasDevicePassword(Positions.node(mc().getSingleplayerServer().overworld(), registry))));
        click("password-remove");
        click("dialog-save");
        expect("the password is removed", () -> !onServer(() -> NetworkService.current().engine()
                .hasDevicePassword(Positions.node(mc().getSingleplayerServer().overworld(), registry))));

        operator(true);
        open(() -> registry);
        click("nav-mine");
        click("delete-rival.craft");
        click("dialog-save");
        expect("the operator deleted the name", () -> !has("rival.craft"));
        click("toast-undo");
        expect("undo brought it back", () -> has("rival.craft"));

        open(() -> rack);
        click("rack-enabled");
        expect("the operator switched the rack off", () -> !rackOn());
        tabTo("rack-enabled");
        press(GLFW.GLFW_KEY_ENTER);
        expect("the keyboard switched it on again", this::rackOn);
        operator(false);

        analyse(() -> good);
        expect("the working path reaches the registry", () -> find("step-0") != null && screen().page().equals("path"));
        analyse(() -> bad);
        expect("a lone interface has a report", () -> find("step-1") != null);
    }

    private void shots(String[] size) {
        var tag = "_" + size[0];
        size(size);
        open(() -> registry);
        shot("registry-find-empty" + tag);
        write("lookup", "acme");
        expect("results at " + size[0], () -> find("found-acme.craft") != null);
        shot("registry-find" + tag);
        click("nav-mine");
        shot("registry-mine" + tag);
        click("manage-acme.craft");
        shot("registry-manage" + tag);
        press(GLFW.GLFW_KEY_ESCAPE);
        click("nav-howto");
        shot("registry-howto" + tag);
        click("help");
        shot("registry-help" + tag);
        press(GLFW.GLFW_KEY_ESCAPE);
        click("nav-settings");
        shot("registry-settings" + tag);

        open(() -> rack);
        shot("rack-overview" + tag);
        click("nav-kept");
        shot("rack-kept" + tag);
        click("nav-advanced");
        shot("rack-advanced" + tag);

        open(() -> second);
        shot("rack-readonly-refused" + tag);
        open(() -> lonely);
        shot("registry-unlinked" + tag);

        analyse(() -> good);
        shot("analyzer-path-ok" + tag);
        analyse(() -> bad);
        shot("analyzer-path-broken" + tag);
        click("nav-nearby");
        shot("analyzer-nearby" + tag);

        operator(true);
        open(() -> registry);
        click("nav-mine");
        shot("registry-operator" + tag);
        operator(false);
    }
}
