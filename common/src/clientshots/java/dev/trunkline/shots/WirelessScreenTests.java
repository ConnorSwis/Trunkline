package dev.trunkline.shots;

import dan200.computercraft.api.ComputerCraftAPI;
import dev.trunkline.core.service.CustomerBook.Change;
import dev.trunkline.client.ui.KitScreen;
import dev.trunkline.mod.gui.screen.RadioView;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import dev.trunkline.mod.ModContent;
import dev.trunkline.mod.block.DeviceBlockEntity;
import dev.trunkline.mod.block.NetworkBlock;
import dev.trunkline.mod.net.NetworkService;
import dev.trunkline.mod.net.Positions;
import io.wispforest.owo.ui.core.Component;
import java.io.File;
import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Difficulty;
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
 * Development tool, never shipped. With {@code -Dtrunkline.wireless=DIR} it clicks and types through the access
 * point, tower, backbone and network interface screens in a real client, checks the effect on the server, takes
 * screenshots at several window sizes, writes the results to DIR and quits. The window is hidden.
 */
public final class WirelessScreenTests {
    private static final Logger LOG = LoggerFactory.getLogger("trunkline-wireless");
    /** Name, framebuffer width and height, GUI scale (0 is auto). */
    private static final String[][] SIZES = { { "720p-scale3", "1280", "720", "3" },
            { "320x240", "1280", "960", "4" }, { "720p-scale2", "1280", "720", "2" },
            { "480p-auto", "854", "480", "0" } };

    private record Step(int delay, BooleanSupplier ready, Runnable action, String what) {
    }

    private final ArrayDeque<Step> steps = new ArrayDeque<>();
    private final List<String> results = new ArrayList<>();
    private File directory;
    private int waited;
    private boolean started;
    private int checks;
    private int failures;
    private BlockPos router, ap, unwiredAp, tower, farTower, foreignTower, first, second, third, nic, computer, idleNic,
            foreign;

    void install() {
        var target = System.getProperty("trunkline.wireless");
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
            createWorld(client);
            script();
            return;
        }
        client.setWindowActive(true);
        if (client.player == null || client.level == null || client.getSingleplayerServer() == null) return;
        var step = steps.peek();
        if (step == null || ++waited < step.delay) return;
        if (!step.ready.getAsBoolean()) {
            if (waited > 600) {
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

    private void createWorld(Minecraft client) {
        client.options.pauseOnLostFocus = false;
        client.options.hideGui = false;
        client.getTutorial().setStep(net.minecraft.client.tutorial.TutorialSteps.NONE);
        var settings = new LevelSettings("trunkline-screens-" + System.currentTimeMillis(), GameType.CREATIVE, false,
                Difficulty.PEACEFUL, false, new GameRules(), WorldDataConfiguration.DEFAULT);
        client.createWorldOpenFlows().createFreshLevel(settings.levelName(), settings,
                new WorldOptions(1L, false, false), registries -> registries.registryOrThrow(Registries.WORLD_PRESET)
                        .getHolderOrThrow(WorldPresets.FLAT).value().createWorldDimensions(),
                client.screen);
    }

    // ---- steps ----

    private void then(int delay, String what, Runnable action) {
        steps.add(new Step(delay, () -> true, action, what));
    }

    private void await(String what, BooleanSupplier condition) {
        steps.add(new Step(2, condition, () -> {
        }, what));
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

    private void check(boolean ok, String what) {
        checks++;
        if (!ok) failures++;
        results.add((ok ? "PASS " : "FAIL ") + what);
        LOG.info("{} {}", ok ? "PASS" : "FAIL", what);
    }

    /** A check of the server's state, which is given a moment to arrive. */
    private void expect(String what, BooleanSupplier condition) {
        steps.add(new Step(2, () -> waited > 100 || condition.getAsBoolean(),
                () -> {
                    boolean ok = condition.getAsBoolean();
                    if (!ok && screen() != null) {
                        LOG.info("Toasts: {}; dialog open: {}",
                                screen().toastTexts().stream().map(c -> c.getString()).toList(), screen().dialog() != null);
                    }
                    check(ok, what);
                }, what));
    }

    private static KitScreen screen() {
        return mc().screen instanceof KitScreen screen ? screen : null;
    }

    private static Component find(String id) {
        return screen() == null ? null : screen().find(id);
    }

    // ---- input, through the callbacks GLFW calls ----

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

    /** Clicks the component, after scrolling it into view. {@code across} is 0..1 over its width. */
    private void click(String id, double across) {
        await(id, () -> find(id) != null);
        then(2, "scroll to " + id, () -> {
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
            point(target.x() + Math.min(target.width() - 1, target.width() * across), target.y() + target.height() / 2.0);
            mouse(GLFW.GLFW_PRESS);
            mouse(GLFW.GLFW_RELEASE);
        });
    }

    private void click(String id) {
        click(id, 0.5);
    }

    private void press(int key) {
        then(2, "key " + key, () -> key(key));
    }

    /** Replaces the text of the field with this id, which is clicked first. */
    private void write(String id, String text) {
        click(id);
        press(GLFW.GLFW_KEY_END);
        then(1, "erase", () -> {
            for (int i = 0; i < 70; i++) key(GLFW.GLFW_KEY_BACKSPACE);
        });
        then(2, "type " + text, () -> text.codePoints().forEach(c -> call(mc().keyboardHandler, "charTyped",
                new Class<?>[] { long.class, int.class, int.class }, mc().getWindow().getWindow(), c, 0)));
    }

    private static boolean saveEnabled() {
        return find("dialog-save") instanceof dev.trunkline.client.ui.Btn button && button.enabled();
    }

    private void noDialog(String what) {
        steps.add(new Step(2, () -> waited > 100 || screen() != null && screen().dialog() == null,
                () -> check(screen() != null && screen().dialog() == null, what), what));
    }

    // ---- the world ----

    private void place(ServerPlayer player, BlockPos pos, Block block, UUID owner) {
        var level = player.serverLevel();
        level.setBlockAndUpdate(pos, block.defaultBlockState());
        if (level.getBlockEntity(pos) instanceof DeviceBlockEntity entity) {
            entity.setOwner(owner);
            NetworkService.current().blockPlaced(level, pos, (NetworkBlock) block, owner);
        }
    }

    private static dev.trunkline.core.graph.NodePos node(BlockPos pos) {
        return Positions.node(mc().getSingleplayerServer().overworld(), pos);
    }

    private static String attribute(BlockPos pos, String key) {
        return NetworkService.current().engine().node(node(pos)).attribute(key);
    }

    private static void set(BlockPos pos, String key, String value) {
        NetworkService.current().changeSettings(node(pos), java.util.Map.of(key, value));
    }

    private void build(ServerPlayer player) {
        var base = player.blockPosition();
        var me = player.getUUID();
        for (var rule : List.of("doDaylightCycle false", "doWeatherCycle false", "doMobSpawning false")) {
            player.server.getCommands().performPrefixedCommand(player.server.createCommandSourceStack(),
                    "gamerule " + rule);
        }
        router = base.offset(0, 0, 4);
        place(player, router, ModContent.ROUTER, me);
        ap = router.offset(3, 0, 0);
        tower = router.offset(-3, 0, 0);
        for (int x = 1; x <= 2; x++) {
            place(player, router.offset(x, 0, 0), ModContent.COPPER_CABLE, me);
            place(player, router.offset(-x, 0, 0), ModContent.COPPER_CABLE, me);
        }
        place(player, ap, ModContent.ACCESS_POINT, me);
        place(player, tower, ModContent.RADIO_TOWER, me);
        for (int y = 1; y <= 4; y++) place(player, tower.above(y), ModContent.TOWER_MAST, me);
        farTower = tower.offset(0, 0, 40);
        place(player, farTower, ModContent.RADIO_TOWER, me);
        foreignTower = tower.offset(20, 0, 30);
        place(player, foreignTower, ModContent.RADIO_TOWER, UUID.randomUUID());
        place(player, router.offset(0, 0, 1), ModContent.COPPER_CABLE, me);
        nic = router.offset(0, 0, 2);
        place(player, nic, ModContent.NETWORK_INTERFACE, me);
        computer = nic.offset(1, 0, 0);
        idleNic = router.offset(6, 0, 3);
        place(player, idleNic, ModContent.NETWORK_INTERFACE, me);
        unwiredAp = router.offset(-30, 0, -20);
        place(player, unwiredAp, ModContent.ACCESS_POINT, me);
        place(player, router.offset(0, 0, -1), ModContent.COPPER_CABLE, me);
        first = router.offset(0, 0, -2);
        place(player, first, ModContent.BACKBONE_TERMINAL, me);
        second = first.offset(40, 0, 0);
        place(player, second, ModContent.BACKBONE_TERMINAL, me);
        third = first.offset(-12, 0, 0);
        place(player, third, ModContent.BACKBONE_TERMINAL, me);
        foreign = base.offset(-30, 0, 2);
        place(player, foreign, ModContent.ACCESS_POINT, UUID.randomUUID());

        var id = ComputerCraftAPI.createUniqueNumberedSaveDir(player.server, "computer");
        var level = player.serverLevel();
        level.setBlockAndUpdate(computer, BuiltInRegistries.BLOCK
                .get(ResourceLocation.fromNamespaceAndPath("computercraft", "computer_normal")).defaultBlockState());
        var tag = new CompoundTag();
        tag.putInt("ComputerId", id);
        tag.putBoolean("On", true);
        tag.putString("Label", "Front desk");
        level.getBlockEntity(computer).loadWithComponents(tag, level.registryAccess());

        player.getAbilities().flying = true;
        player.onUpdateAbilities();
    }

    private final List<String> devices = new ArrayList<>();

    /** Names the networks and gives the access point and tower some connected devices. */
    private void populate(ServerPlayer player) {
        var engine = NetworkService.current().engine();
        set(ap, "ssid", "Homestead");
        set(tower, "channel", "valley");
        set(farTower, "channel", "valley");
        set(foreignTower, "channel", "hilltop");
        set(unwiredAp, "ssid", "Shed");
        var names = new String[] { "Kitchen pocket", "Miner turtle", "Farm turtle" };
        var at = new BlockPos[] { ap.offset(0, 0, 3), ap.offset(9, 0, 0), ap.offset(0, 0, 14) };
        for (int i = 0; i < names.length; i++) {
            var id = engine.newDeviceId();
            engine.attachWireless(100 + i, "wlan0", id, node(at[i]));
            engine.configureWireless(100 + i, "wlan0", "", "");
            engine.host(100 + i).start();
            engine.router(node(router)).change(id, new Change().name(names[i]));
            devices.add(id.toString());
        }
    }

    private void open(Supplier<BlockPos> at) {
        then(2, "close", () -> mc().setScreen(null));
        then(10, "open", () -> server(player -> {
            var pos = at.get();
            player.teleportTo(player.serverLevel(), pos.getX() + 0.5, pos.getY() + 1, pos.getZ() - 1.5, 0, 30);
            NetworkService.current().screens().open(player, pos);
        }));
        await("a screen", () -> screen() != null);
    }

    // ---- the flows ----

    private void script() {
        then(60, "build", () -> server(this::build));
        then(20, "window", () -> resize("1280", "720", "3"));
        then(40, "populate", () -> server(this::populate));
        then(200, "settle", () -> {
        });
        flows();
        for (var size : SIZES) shots(size);
        then(10, "finish", () -> {
            results.add("Wireless screen checks: " + checks + " run, " + failures + " failed");
            try {
                Files.write(new File(directory, "wireless-results.txt").toPath(), results);
            } catch (IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
            LOG.info("Wireless screen checks: {} run, {} failed", checks, failures);
            mc().stop();
        });
    }

    private static boolean has(BlockPos pos, int clients, int blocked) {
        var view = NetworkService.current().screens().current(mc().getSingleplayerServer().getPlayerList()
                .getPlayer(mc().player.getUUID()));
        return view instanceof RadioView radio && radio.clients().size() == clients && radio.blocked().size() == blocked;
    }

    private void flows() {
        // Access point: name, password with show, carrier, block with undo, unblock.
        open(() -> ap);
        then(5, "clients", () -> check(onServer(() -> has(ap, 3, 0)), "three devices are connected"));
        click("nav-network");
        click("edit-name");
        write("field-name", "");
        then(3, "empty", () -> check(!saveEnabled(), "an empty network name cannot be saved"));
        write("field-name", "Base camp");
        then(3, "kept", () -> server(player -> set(ap, "carrier", "old.craft")));
        then(30, "live update", () -> check(screen().dialog() != null
                && screen().rootComponent().focusHandler().focused() != null,
                "a live update keeps the dialog and focus"));
        click("dialog-save");
        then(5, "stale", () -> {
        });
        expect("a save over a change made elsewhere is refused first", () -> screen().dialog() != null
                && onServer(() -> attribute(ap, "ssid").equals("Homestead")));
        click("dialog-save");
        noDialog("saving again works");
        expect("the typed name was saved", () -> onServer(() -> attribute(ap, "ssid").equals("Base camp")));
        click("edit-security");
        click("seg-security", 0.75);
        then(3, "need", () -> check(!saveEnabled(), "a password network needs a password"));
        write("field-key", "blue-fox-42-lamp");
        shot("ap-password-hidden_720p-scale3");
        click("key-show");
        shot("ap-password-shown_720p-scale3");
        click("dialog-save");
        expect("the password is set", () -> onServer(() -> attribute(ap, "key").equals("blue-fox-42-lamp")));
        click("edit-security");
        click("seg-security", 0.25);
        click("dialog-save");
        expect("the network is open again", () -> onServer(() -> attribute(ap, "key").isEmpty()));
        click("edit-carrier");
        write("field-carrier", "no spaces allowed");
        then(3, "bad", () -> check(!saveEnabled(), "a bad carrier cannot be saved"));
        write("field-carrier", "tel.craft");
        press(GLFW.GLFW_KEY_ENTER);
        expect("Enter saves the carrier", () -> onServer(() -> attribute(ap, "carrier").equals("tel.craft")));
        click("remove-carrier");
        click("dialog-save");
        expect("the carrier is removed", () -> onServer(() -> attribute(ap, "carrier").isEmpty()));
        shot("ap-toast-undo_720p-scale3");
        click("toast-undo");
        expect("undo restores the carrier", () -> onServer(() -> attribute(ap, "carrier").equals("tel.craft")));
        click("nav-devices");
        then(5, "one", () -> {
        });
        then(2, "block", () -> {
            var rest = new ArrayDeque<>(steps);
            steps.clear();
            var id = devices.get(0);
            click("block-" + id);
            then(3, "asks", () -> check(screen().dialog() != null, "block asks first"));
            click("dialog-save");
            expect("the device is blocked and gone", () -> onServer(() -> has(ap, 2, 1)));
            shot("ap-devices-blocked_720p-scale3");
            click("toast-undo");
            expect("undo lets it back", () -> onServer(() -> has(ap, 3, 0)));
            click("block-" + id);
            click("dialog-save");
            click("unblock-" + id);
            expect("unblock lets it back", () -> onServer(() -> has(ap, 3, 0)));
            steps.addAll(rest);
        });
        click("nav-settings");
        click("password-edit");
        write("field-password", "correct horse");
        click("dialog-save");
        expect("the device password is set", () -> onServer(
                () -> NetworkService.current().engine().hasDevicePassword(node(ap))));
        click("close");
        expect("the cross closes the screen", () -> mc().screen == null);

        // Tower: pick the channel others use, then type one.
        open(() -> tower);
        shot("tower-overview-flow_720p-scale3");
        click("nav-network");
        click("edit-name");
        click("dd-channel");
        shot("tower-channel-list_720p-scale3");
        click("option-hilltop");
        shot("tower-channel-taken_720p-scale3");
        click("dialog-save");
        expect("the picked channel is used", () -> onServer(() -> attribute(tower, "channel").equals("hilltop")));
        click("edit-name");
        click("dd-channel");
        click("option-\u0001");
        write("field-name", "valley");
        click("dialog-save");
        expect("the typed channel is used", () -> onServer(() -> attribute(tower, "channel").equals("valley")));

        // Backbone: connect from the list, unpair with confirm, undo.
        open(() -> first);
        shot("backbone-unpaired-flow_720p-scale3");
        then(3, "connect", () -> {
            var rest = new ArrayDeque<>(steps);
            steps.clear();
            click("connect-" + node(second));
            expect("the terminals are linked", () -> onServer(() -> attribute(first, "pair").equals(node(second).toString())));
            click("unpair");
            then(3, "asks", () -> check(screen().dialog() != null, "unpair asks first"));
            click("dialog-cancel");
            then(3, "kept", () -> check(!onServer(() -> attribute(first, "pair")).isEmpty(), "cancel keeps the link"));
            click("unpair");
            click("dialog-save");
            expect("unpaired", () -> onServer(() -> attribute(first, "pair").isEmpty()));
            click("toast-undo");
            expect("undo links them again", () -> onServer(() -> !attribute(first, "pair").isEmpty()));
            steps.addAll(rest);
        });

        // Network interface: manual address and back.
        open(() -> nic);
        click("edit-address");
        click("seg-address", 0.75);
        write("field-address", "10.0.9");
        then(3, "bad", () -> check(!saveEnabled(), "an incomplete address cannot be saved"));
        write("field-address", "10.0.9.5/24");
        write("field-router", "10.0.8.1");
        then(3, "outside", () -> check(!saveEnabled(), "a router outside the range cannot be saved"));
        write("field-router", "10.0.9.1");
        write("field-dns", "10.0.9.2");
        click("dialog-save");
        expect("the manual address is applied", () -> screen().find("remove-address") != null);
        shot("nic-manual_720p-scale3");
        click("remove-address");
        click("dialog-save");
        expect("automatic again", () -> screen().find("remove-address") == null);
        click("toast-undo");
        expect("undo restores the manual address", () -> screen().find("remove-address") != null);
        click("remove-address");
        click("dialog-save");

        // Somebody else's access point.
        open(() -> foreign);
        then(5, "read-only", () -> check(find("nav-network") == null && find("go-network") == null,
                "another player's access point offers nothing to change"));
        shot("ap-readonly_720p-scale3");
    }

    /** Presses Tab until the component has the focus. */
    private void tabTo(String id) {
        steps.add(new Step(2, () -> {
            var target = find(id);
            if (target == null) return false;
            var focused = screen().rootComponent().focusHandler().focused();
            if (focused == target) return true;
            key(GLFW.GLFW_KEY_TAB);
            return false;
        }, () -> {
        }, "Tab to " + id));
    }

    // ---- screenshots ----

    private static void resize(String width, String height, String scale) {
        var window = mc().getWindow();
        double ratio = window.getScreenWidth() == 0 ? 1 : (double) window.getWidth() / window.getScreenWidth();
        GLFW.glfwSetWindowSize(window.getWindow(), (int) (Integer.parseInt(width) / ratio),
                (int) (Integer.parseInt(height) / ratio));
        mc().options.guiScale().set(Integer.parseInt(scale));
        mc().resizeDisplay();
    }

    private void shot(String name) {
        then(2, "pointer away", () -> point(0, 0));
        then(14, "shot " + name, () -> {
            try (var image = Screenshot.takeScreenshot(mc().getMainRenderTarget())) {
                image.writeToFile(new File(directory, name + ".png"));
                LOG.info("Wrote {} at {}x{}", name, mc().getWindow().getGuiScaledWidth(),
                        mc().getWindow().getGuiScaledHeight());
            } catch (IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        });
    }

    private void shots(String[] size) {
        var tag = "_" + size[0];
        then(10, "size " + size[0], () -> {
            mc().setScreen(null);
            resize(size[1], size[2], size[3]);
        });
        then(10, "size applied", () -> mc().resizeDisplay());
        then(100, "toasts gone", () -> {
        });
        open(() -> ap);
        shot("ap-overview" + tag);
        click("nav-devices");
        shot("ap-devices" + tag);
        click("nav-network");
        shot("ap-network" + tag);
        click("edit-security");
        click("seg-security", 0.75);
        write("field-key", "hunter2");
        shot("ap-security-dialog" + tag);
        press(GLFW.GLFW_KEY_ESCAPE);
        click("dialog-save");
        click("help");
        shot("ap-help" + tag);
        press(GLFW.GLFW_KEY_ESCAPE);
        click("nav-settings");
        shot("ap-settings" + tag);
        open(() -> unwiredAp);
        shot("ap-problem" + tag);
        click("nav-devices");
        shot("ap-empty" + tag);
        open(() -> tower);
        shot("tower-overview" + tag);
        click("nav-network");
        click("edit-name");
        shot("tower-channel-dialog" + tag);
        press(GLFW.GLFW_KEY_ESCAPE);
        open(() -> first);
        shot("backbone-linked" + tag);
        click("unpair");
        shot("backbone-unpair-confirm" + tag);
        press(GLFW.GLFW_KEY_ESCAPE);
        open(() -> third);
        shot("backbone-unpaired" + tag);
        then(2, "ask to move a link", () -> {
            var rest = new ArrayDeque<>(steps);
            steps.clear();
            click("connect-" + node(first));
            shot("backbone-move-confirm" + tag);
            press(GLFW.GLFW_KEY_ESCAPE);
            steps.addAll(rest);
        });
        open(() -> nic);
        shot("nic-overview" + tag);
        click("edit-address");
        click("seg-address", 0.75);
        shot("nic-address-dialog" + tag);
        press(GLFW.GLFW_KEY_ESCAPE);
        click("dialog-save");
        open(() -> idleNic);
        shot("nic-problem" + tag);
    }
}
