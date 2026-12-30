package dev.trunkline.shots;

import dev.trunkline.core.service.CustomerBook.Change;
import dev.trunkline.client.locked.LockedScreen;
import dev.trunkline.client.locker.KeypadScreen;
import dev.trunkline.client.ui.KitScreen;
import dev.trunkline.core.addr.Cidr;
import dev.trunkline.core.addr.Ip4;
import dev.trunkline.core.firewall.Rule;
import dev.trunkline.core.router.Router;
import dev.trunkline.mod.ModContent;
import dev.trunkline.mod.block.DeviceBlockEntity;
import dev.trunkline.mod.block.NetworkBlock;
import dev.trunkline.mod.locker.LockerBlockEntity;
import dev.trunkline.mod.locker.LockerMenu;
import dev.trunkline.mod.locker.LockerScreens;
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
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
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
 * Development tool, never shipped. With {@code -Dtrunkline.ui=DIR} it tests the router and switch screens in a
 * real client by clicking and typing through the game's own mouse and keyboard callbacks, checks the effect on
 * the server, takes screenshots at several window sizes, writes the results to DIR and quits. The window is
 * hidden, so that the person at this computer keeps their mouse.
 */
public final class ScreenTests {
    private static final Logger LOG = LoggerFactory.getLogger("trunkline-screens");
    private static final int DEVICES = 30;
    /** Name, framebuffer width and height, GUI scale (0 is auto). */
    private static final String[][] SIZES = { { "720p-scale2", "1280", "720", "2" },
            { "720p-scale3", "1280", "720", "3" }, { "720p-scale4", "1280", "720", "4" },
            { "480p-auto", "854", "480", "0" }, { "320x240", "1280", "960", "4" } };

    private record Step(int delay, BooleanSupplier ready, Runnable action, String what) {
    }

    private final ArrayDeque<Step> steps = new ArrayDeque<>();
    private final List<String> results = new ArrayList<>();
    private File directory;
    private int waited;
    private boolean started;
    private int checks;
    private int failures;
    private BlockPos router;
    private BlockPos lonely;
    private BlockPos foreign;
    private BlockPos switchBlock;
    private BlockPos locker;

    void install() {
        var target = System.getProperty("trunkline.ui");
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
        // A screen which does not scroll shows a long page a screenful at a time: turn to it, as a player does.
        var back = new boolean[1];
        steps.add(new Step(2, () -> {
            if (find(id) != null) return true;
            if (waited % 10 == 0 && screen() != null && screen().dialog() == null) {
                if (!back[0] && !turn("sheet-next")) back[0] = true;
                if (back[0]) turn("sheet-back");
            }
            return false;
        }, () -> {
        }, id));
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

    /** Shows one of the four parts of the port dialog: port, address, devices, DNS. */
    private void portTab(int part) {
        click("dialog-tabs", (part + 0.5) / 4);
    }

    /** The second part of the customer page: how much, how fast, how long. */
    private void planLimits() {
        click("dialog-tabs", 0.75);
    }

    private void click(String id) {
        click(id, 0.5);
    }

    private static boolean turn(String id) {
        if (!(find(id) instanceof dev.trunkline.client.ui.Btn button) || !button.enabled()) return false;
        point(button.x() + button.width() / 2.0, button.y() + button.height() / 2.0);
        mouse(GLFW.GLFW_PRESS);
        mouse(GLFW.GLFW_RELEASE);
        return true;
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

    private Router router(BlockPos pos) {
        return NetworkService.current().engine().router(Positions.node(mc().getSingleplayerServer().overworld(), pos));
    }

    private void build(ServerPlayer player) {
        var base = player.blockPosition();
        var me = player.getUUID();
        for (var rule : List.of("doDaylightCycle false", "doWeatherCycle false", "doMobSpawning false")) {
            player.server.getCommands().performPrefixedCommand(player.server.createCommandSourceStack(),
                    "gamerule " + rule);
        }
        router = base.offset(0, 0, 3);
        place(player, router, ModContent.ROUTER, me);
        // East: a cable with a computer on each side of it.
        for (int x = 1; x <= DEVICES / 2; x++) {
            place(player, router.offset(x, 0, 0), ModContent.COPPER_CABLE, me);
            place(player, router.offset(x, 0, 1), ModContent.NETWORK_INTERFACE, me);
            place(player, router.offset(x, 0, -1), ModContent.NETWORK_INTERFACE, me);
        }
        // West: a switch with two computers. North: a second router.
        switchBlock = router.offset(-1, 0, 0);
        place(player, switchBlock, ModContent.NETWORK_SWITCH, me);
        place(player, switchBlock.offset(-1, 0, 0), ModContent.NETWORK_INTERFACE, me);
        place(player, switchBlock.offset(0, 0, 1), ModContent.NETWORK_INTERFACE, me);
        place(player, router.offset(0, 0, -1), ModContent.FIBER_CABLE, me);
        place(player, router.offset(0, 0, -2), ModContent.ROUTER, me);
        lonely = base.offset(-4, 0, 2);
        place(player, lonely, ModContent.ROUTER, me);
        foreign = base.offset(4, 0, 8);
        place(player, foreign, ModContent.ROUTER, UUID.randomUUID());
        locker = base.offset(-4, 0, 5);
        place(player, locker, ModContent.LOCKER, me);
        player.getAbilities().flying = true;
        player.onUpdateAbilities();
    }

    /** The network has seen the blocks by now: give the interfaces to computers. */
    private void plug(ServerPlayer player) {
        var sockets = new ArrayList<BlockPos>();
        for (int x = 1; x <= DEVICES / 2; x++) {
            sockets.add(router.offset(x, 0, 1));
            sockets.add(router.offset(x, 0, -1));
        }
        sockets.add(switchBlock.offset(-1, 0, 0));
        sockets.add(switchBlock.offset(0, 0, 1));
        var engine = NetworkService.current().engine();
        // The second router is on the same wire. Two routers which both hand out addresses would share the
        // computers between them by chance; this one is only there to be a neighbour.
        var second = router(router.offset(0, 0, -2));
        var lan = second.ports().getFirst().config();
        second.setPort(0, new dev.trunkline.core.router.PortConfig(lan.address(), lan.auto(), false,
                lan.rangeStart(), lan.rangeEnd(), lan.dns(), lan.enabled()));
        int id = 1;
        for (var socket : sockets) {
            var node = Positions.node(player.level(), socket);
            if (engine.node(node) == null) {
                check(false, "no node at " + socket.subtract(router) + ": " + player.level().getBlockState(socket));
                continue;
            }
            engine.attachNic(id, "eth0", node);
            engine.host(id++).start();
        }
    }

    private void open(Supplier<BlockPos> at) {
        openInto(at);
        await("a screen", () -> screen() != null);
    }

    private void openInto(Supplier<BlockPos> at) {
        then(2, "close", () -> mc().setScreen(null));
        // The closed screen's goodbye arrives first, as it does when a player right-clicks again.
        then(10, "open", () -> {
            server(player -> {
                var pos = at.get();
                player.teleportTo(player.serverLevel(), pos.getX() + 0.5, pos.getY() + 1, pos.getZ() - 1.5, 0, 30);
                NetworkService.current().screens().open(player, pos);
            });
        });
    }

    private void role(ServerPlayer player, String role) {
        NetworkService.current().changeSettings(Positions.node(player.level(), router), java.util.Map.of(
                dev.trunkline.mod.block.DeviceSettings.ROLE, role, dev.trunkline.mod.block.DeviceSettings.WAN, "auto"));
    }

    /** Every computer of the router's network is listed and has an address in {@code range}. */
    private boolean allAddressed(String range) {
        return onServer(() -> {
            var here = router(router).devices().stream().filter(d -> d.attached() && d.hostId() > 0).toList();
            return here.size() >= DEVICES && here.stream()
                    .allMatch(d -> d.address() != null && Cidr.parse(range).contains(d.address()));
        });
    }

    private DeviceAddress device(int index) {
        var devices = onServer(() -> router(router).devices().stream().filter(d -> d.attached() && d.hostId() > 0)
                .sorted((a, b) -> Integer.compare(a.hostId(), b.hostId())).toList());
        var device = devices.get(index);
        return new DeviceAddress(device.id().toString(), String.valueOf(device.address()));
    }

    private record DeviceAddress(String id, String address) {
    }

    /** The owner's keypad: the screen under it stays, and the code typed on it opens the slot. */
    private void lockerKeypad() {
        then(2, "close", () -> mc().setScreen(null));
        then(10, "open the locker", () -> server(player -> {
            var level = player.serverLevel();
            var entity = (LockerBlockEntity) level.getBlockEntity(locker);
            entity.contents().rows.set(0, new ItemStack(Items.DIAMOND));
            entity.setCode(0, "1234");
            entity.stored();
            player.teleportTo(level, locker.getX() + 0.5, locker.getY() + 1, locker.getZ() - 1.5, 0, 30);
            LockerScreens.open(player, entity);
        }));
        click("owner-page");
        click("keypad");
        await("the keypad", () -> mc().screen instanceof KeypadScreen);
        then(10, "type the code", () -> "1234".codePoints().forEach(c -> call(mc().keyboardHandler, "charTyped",
                new Class<?>[] { long.class, int.class, int.class }, mc().getWindow().getWindow(), c, 0)));
        expect("the code typed on the owner's keypad opens the slot", () -> onServer(() -> mc()
                .getSingleplayerServer().getPlayerList().getPlayer(mc().player.getUUID()).containerMenu
                instanceof LockerMenu));
    }

    // ---- the flows ----

    private void script() {
        then(60, "build", () -> server(this::build));
        then(20, "window", () -> resize("1280", "720", "2"));
        then(20, "plug", () -> server(this::plug));
        then(200, "addresses", () -> {
        });
        if (!Boolean.getBoolean("trunkline.plansOnly")) {
            flows();
            for (var size : SIZES) shots(size);
            readOnlyAndSwitch();
            lockerKeypad();
        }
        plans();
        then(10, "finish", () -> {
            results.add("Screen checks: " + checks + " run, " + failures + " failed");
            try {
                Files.write(new File(directory, "results.txt").toPath(), results);
            } catch (IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
            LOG.info("Screen checks: {} run, {} failed", checks, failures);
            mc().stop();
        });
    }

    private void flows() {
        open(() -> router);
        expect("all computers have addresses", () -> onServer(() -> router(router).devices().stream()
                .filter(d -> d.attached() && d.address() != null).count()) >= DEVICES);

        // A port, by mouse: name it, give it a manual address, save.
        click("nav-ports");
        click("edit-port-5");
        write("field-name", "Workshop");
        portTab(1);
        click("seg-address", 0.75);
        write("field-address", "10.44.0");
        then(3, "invalid", () -> check(!saveEnabled(), "Save is disabled while the address is incomplete"));
        write("field-address", "10.44.0.1/24");
        then(3, "valid", () -> check(saveEnabled(), "Save is enabled for a valid address"));
        click("dialog-save");
        noDialog("the port dialog closes after saving");
        expect("the port has its name and manual address", () -> onServer(() -> {
            var config = router(router).ports().get(5).config();
            return router(router).portName(5).equals("Workshop") && !config.auto()
                    && Cidr.parse("10.44.0.1/24").equals(config.address());
        }));
        expect("computers on the port move to the new range", () -> allAddressed("10.44.0.0/24"));


        // Unsaved changes: Esc asks, keeps the form on Cancel, drops it on Discard.
        click("edit-port-5");
        write("field-name", "Scrapped");
        press(GLFW.GLFW_KEY_ESCAPE);
        then(3, "asked", () -> check(screen().dialog() != null && find("field-name") == null,
                "Esc on a changed form asks before discarding"));
        click("dialog-cancel");
        then(3, "kept", () -> check(find("field-name") != null, "Cancel returns to the form"));
        press(GLFW.GLFW_KEY_ESCAPE);
        click("dialog-save");
        noDialog("Discard closes the form");
        expect("the discarded name was not saved", () -> onServer(() -> router(router).portName(5).equals("Workshop")));

        // A change elsewhere while typing: the text stays, the save is refused once, then accepted.
        click("edit-port-5");
        write("field-name", "Lab");
        then(2, "change elsewhere", () -> server(player -> router(router).setPortName(4, "Office")));
        then(30, "typed text kept", () -> {
            var focused = screen().rootComponent().focusHandler().focused();
            check(focused != null && screen().dialog() != null, "a live update keeps the dialog and focus");
            server(player -> {
            });
        });
        click("dialog-save");
        expect("a save based on old settings is refused", () -> screen().dialog() != null
                && onServer(() -> router(router).portName(5).equals("Workshop")));
        click("dialog-save");
        noDialog("saving again after the warning works");
        expect("the text typed before the update was saved", () -> onServer(() -> router(router).portName(5)
                .equals("Lab")));

        // Rules: add from a preset, edit, duplicate, reorder, delete with undo.
        click("nav-rules");
        click("add-rule");
        click("dd-preset");
        click("option-block_service");
        click("dd-service");
        click("option-CHAT");
        click("dialog-save");
        noDialog("the rule dialog closes");
        expect("a chat blocking rule exists", () -> onServer(() -> router(router).firewall()
                .equals(List.of(new Rule(false, null, null, null, 6667, 6667)))));
        click("edit-rule-0");
        click("dd-service");
        click("option-CUSTOM");
        write("field-ports", "90-80");
        then(3, "bad range", () -> check(!saveEnabled(), "a backwards port range cannot be saved"));
        write("field-ports", "8000-8100");
        click("dialog-save");
        expect("the rule was edited", () -> onServer(() -> router(router).firewall()
                .equals(List.of(new Rule(false, null, null, null, 8000, 8100)))));
        click("add-rule");
        click("dd-preset");
        click("option-custom");
        then(5, "no action yet", () -> check(!saveEnabled(), "a custom rule cannot be saved before Block or Allow"));
        click("seg-action", 0.75);
        click("dd-service");
        click("option-WEB");
        click("dialog-save");
        expect("a custom allow rule was added after it", () -> onServer(() -> router(router).firewall().size() == 2
                && router(router).firewall().get(1).equals(new Rule(true, null, null, null, 80, 80))));
        click("up-rule-1");
        expect("the arrow moves the rule up", () -> onServer(() -> router(router).firewall().getFirst().allow()));
        click("copy-rule-0");
        expect("duplicate adds a copy", () -> onServer(() -> router(router).firewall().size() == 3));
        click("delete-rule-2");
        then(3, "asks", () -> check(screen().dialog() != null, "delete asks first"));
        click("dialog-save");
        expect("the rule is gone", () -> onServer(() -> router(router).firewall().size() == 2));
        shot("rules-deleted-toast_720p-scale2");
        click("toast-undo");
        expect("undo brings it back in place", () -> onServer(() -> router(router).firewall().size() == 3
                && router(router).firewall().get(2).portLow() == 8000));

        // A removal asked about before the list changed removes nothing; nor does an edit of that list.
        click("delete-rule-0");
        then(2, "change the rules elsewhere", () -> server(player -> {
            var rules = new ArrayList<>(router(router).firewall());
            java.util.Collections.swap(rules, 0, 2);
            router(router).setFirewall(rules);
        }));
        var seen = new ArrayList<Rule>();
        then(30, "rules seen", () -> seen.addAll(onServer(() -> router(router).firewall())));
        click("dialog-save");
        then(30, "stale delete", () -> check(onServer(() -> router(router).firewall().equals(seen)),
                "a delete confirmed after the list changed removes nothing"));
        click("edit-rule-0");
        then(2, "change the rules elsewhere", () -> server(player -> {
            var rules = new ArrayList<>(router(router).firewall());
            java.util.Collections.swap(rules, 0, 2);
            router(router).setFirewall(rules);
        }));
        then(30, "rules seen", () -> {
            seen.clear();
            seen.addAll(onServer(() -> router(router).firewall()));
        });
        click("dialog-save");
        noDialog("a stale rule form closes instead of offering to save again");
        expect("it overwrote nothing", () -> onServer(() -> router(router).firewall().equals(seen)));

        // Enter after a button opened a dialog is for the dialog, and Enter on two choices does not pick one.
        click("add-rule");
        click("dd-preset");
        click("option-custom");
        tabTo("seg-action");
        press(GLFW.GLFW_KEY_ENTER);
        then(3, "no choice", () -> check(!saveEnabled(), "Enter on Block or Allow chooses neither"));
        press(GLFW.GLFW_KEY_SPACE);
        then(3, "chosen", () -> check(saveEnabled(), "Space chooses one"));
        press(GLFW.GLFW_KEY_ESCAPE);
        click("dialog-save");
        noDialog("the unsaved rule is discarded");
        click("edit-rule-0");
        press(GLFW.GLFW_KEY_ENTER);
        noDialog("Enter right after opening saves the dialog");

        // A custom address range follows the subnet being typed, without losing the box.
        click("nav-ports");
        click("edit-port-5");
        portTab(2);
        click("seg-range", 0.75);
        portTab(1);
        write("field-address", "10.45.0.1/24");
        then(5, "range follows", () -> check(saveEnabled() && screen().rootComponent().focusHandler().focused()
                != null && "field-address-box".equals(screen().rootComponent().focusHandler().focused().id()),
                "the address box keeps the focus while the range follows"));
        click("dialog-save");
        expect("the range saved is in the new subnet", () -> onServer(() -> {
            var config = router(router).ports().get(5).config();
            var subnet = Cidr.parse("10.45.0.0/24");
            return config.rangeStart() != null && subnet.contains(config.rangeStart())
                    && subnet.contains(config.rangeEnd());
        }));
        click("edit-port-5");
        portTab(1);
        write("field-address", "10.44.0.1/24");
        portTab(2);
        click("seg-range", 0.25);
        click("dialog-save");
        noDialog("the port is back on its old range");
        // Listed again and addressed: an empty list would pass the second half by itself.
        expect("computers are back", () -> allAddressed("10.44.0.0/24"));
        click("nav-rules");

        // Keyboard only: Tab to Add, Enter, choose in the dialog, Enter to save.
        then(2, "focus nothing", () -> screen().rootComponent().focusHandler().focus(null, null));
        tabTo("add-rule");
        press(GLFW.GLFW_KEY_ENTER);
        tabTo("dd-preset");
        press(GLFW.GLFW_KEY_ENTER);
        tabTo("option-web_only");
        press(GLFW.GLFW_KEY_ENTER);
        tabTo("dialog-save");
        press(GLFW.GLFW_KEY_ENTER);
        expect("the keyboard alone added the web-only rules", () -> onServer(() -> router(router).firewall().size() == 6));

        // Devices: search, rename, reserve, block, unblock.
        click("nav-devices");
        then(5, "search shown", () -> check(find("search") != null, "a long list has a search box"));
        then(2, "name devices", () -> server(player -> {
        }));
        then(2, "rename by dialog", () -> {
            var first = device(0);
            var steps0 = new ArrayDeque<>(steps);
            steps.clear();
            click("edit-device-" + first.id());
            write("field-name", "Front desk till");
            click("toggle-reserve");
            write("field-reserved", "10.44.0.200");
            click("dialog-save");
            noDialog("the device dialog closes");
            expect("the device is named and reserved", () -> onServer(() -> {
                var id = dev.trunkline.core.addr.DeviceId.parse(first.id());
                var record = router(router).record(id);
                return record != null && "Front desk till".equals(record.name())
                        && Ip4.parse("10.44.0.200").equals(record.address());
            }));
            expect("the computer takes the reserved address", () -> device(0).address().equals("10.44.0.200"));
            write("search", "front");
            then(5, "found", () -> check(find("edit-device-" + first.id()) != null
                    && find("edit-device-" + device(1).id()) == null, "search narrows the list"));
            click("block-device-" + first.id());
            expect("the device is blocked", () -> onServer(() -> router(router).barred().size() == 1));
            click("toast-undo");
            expect("undo unblocks it", () -> onServer(() -> router(router).barred().isEmpty()));
            write("search", "");
            click("edit-device-" + first.id());
            click("forget-device-" + first.id());
            click("dialog-save");
            expect("the device is forgotten", () -> onServer(() -> router(router).records().stream().allMatch(r -> r.address() == null)));
            click("toast-undo");
            expect("undo restores its name and reservation", () -> onServer(() -> {
                var id = dev.trunkline.core.addr.DeviceId.parse(first.id());
                var record = router(router).record(id);
                return record != null && "Front desk till".equals(record.name())
                        && Ip4.parse("10.44.0.200").equals(record.address());
            }));
            steps.addAll(steps0);
        });

        // Routes: add, edit, delete and undo. A home router offers none, so it becomes a routed one for this.
        click("nav-routes");
        then(3, "no routes at home", () -> check(find("add-route") == null && find("empty-add") == null,
                "a home router offers no route of one's own"));
        then(10, "a routed router", () -> server(player -> role(player, "routed")));
        click("nav-overview");
        click("nav-routes");
        click("add-route");
        write("field-prefix", "172.16.0.0");
        then(3, "bad prefix", () -> check(!saveEnabled(), "a range without a size cannot be saved"));
        write("field-prefix", "172.16.0.0/16");
        click("dd-via");
        click("option-custom");
        write("field-via", "10.44.0.9");
        shot("route-add");
        click("dialog-save");
        expect("the route exists", () -> onServer(() -> hasRoute("172.16.0.0/16", 1)));
        click("edit-route-172.16.0.0-16");
        click("stepper-metric", 0.95);
        click("dialog-save");
        expect("its priority changed", () -> onServer(() -> hasRoute("172.16.0.0/16", 2)));
        click("delete-route-172.16.0.0-16");
        click("dialog-save");
        expect("the route is gone", () -> onServer(() -> !hasRoute("172.16.0.0/16", 2)));
        click("toast-undo");
        expect("undo restores the route", () -> onServer(() -> hasRoute("172.16.0.0/16", 2)));
        then(10, "a home router again", () -> server(player -> role(player, "home")));

        // Settings: the name, the password, trust.
        click("nav-settings");
        click("rename");
        write("field-name", "Base camp");
        press(GLFW.GLFW_KEY_ENTER);
        expect("Enter saves the name", () -> onServer(() -> router(router).name().equals("Base camp")));
        then(5, "trust", () -> {
            var other = onServer(() -> router(router).neighbours().getFirst().id().toString());
            var rest = new ArrayDeque<>(steps);
            steps.clear();
            click("trust-" + other, 0.2);
            expect("the neighbour is trusted", () -> onServer(() -> router(router).trusted().size() == 1));
            steps.addAll(rest);
        });
        passwordFlows();
        // Closing and opening again.
        click("close");
        expect("the cross closes the screen", () -> mc().screen == null);
    }

    /** The password, on the Access page: set it, meet the locked screen, get in again, change it, take it away. */
    private void passwordFlows() {
        click("nav-access");
        click("password-edit");
        write("field-password", "correct horse");
        click("dialog-save");
        expect("the password is set", () -> passwordIs("correct horse"));
        noDialog("the password dialog closes");
        click("lock-now");
        await("the locked screen", () -> mc().screen instanceof LockedScreen);
        shot("locked");
        openInto(() -> router);
        then(20, "locked", () -> check(mc().screen instanceof LockedScreen,
                "opening it again shows the locked screen and nothing of the router"));
        typed("wrong horse");
        then(20, "refused", () -> check(mc().screen instanceof LockedScreen, "a wrong password does not open it"));
        typed("correct horse");
        await("unlocked", () -> screen() != null);
        then(5, "open again", () -> check(find("nav-access") != null, "the password opens the router"));
        click("nav-access");
        click("password-edit");
        write("field-password", "battery staple");
        click("dialog-save");
        expect("the password is changed", () -> passwordIs("battery staple"));
        noDialog("the change closes");
        click("password-remove");
        click("dialog-save");
        expect("the password is removed", () -> onServer(() -> !NetworkService.current().engine()
                .hasDevicePassword(Positions.node(mc().getSingleplayerServer().overworld(), router))));
        open(() -> router);
        then(5, "not locked", () -> check(screen() != null, "without a password it opens at once"));
    }

    private boolean passwordIs(String password) {
        return onServer(() -> NetworkService.current().engine().checkDevicePassword(
                Positions.node(mc().getSingleplayerServer().overworld(), router),
                password.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
    }

    /** Types into the field which has the focus, as the locked screen's has, and presses Enter. */
    private void typed(String text) {
        then(3, "type a password", () -> text.codePoints().forEach(c -> call(mc().keyboardHandler, "charTyped",
                new Class<?>[] { long.class, int.class, int.class }, mc().getWindow().getWindow(), c, 0)));
        press(GLFW.GLFW_KEY_ENTER);
    }

    /** The router's computers in the order they were plugged in: thirty on the cable, then two on the switch. */
    private static List<Router.Device> computers(Router router) {
        return router.devices().stream().filter(d -> d.attached() && d.hostId() > 0)
                .sorted((a, b) -> Integer.compare(a.hostId(), b.hostId())).toList();
    }

    private boolean hasRoute(String prefix, int metric) {
        return router(router).routes().stream()
                .anyMatch(r -> r.prefix().toString().equals(prefix) && r.metric() == metric);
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
        then(10, "size applied", () -> {
            mc().resizeDisplay();
            server(player -> {
                var one = router(router);
                one.setName("Base camp");
                one.setPortName(2, "The very long name of a port");
                var first = computers(one).getFirst();
                one.change(first.id(), new Change().name("A computer with a very long name"));
            });
        });
        open(() -> router);
        shot("overview" + tag);
        click("nav-ports");
        shot("ports" + tag);
        click("edit-port-5");
        shot("port-edit" + tag);
        portTab(1);
        write("field-address", "10.44.0");
        shot("port-edit-error" + tag);
        // The form was changed, so leaving asks first.
        press(GLFW.GLFW_KEY_ESCAPE);
        click("dialog-save");
        click("nav-devices");
        shot("devices-30" + tag);
        then(2, "first device", () -> {
            var rest = new ArrayDeque<>(steps);
            steps.clear();
            click("edit-device-" + device(0).id());
            shot("device-edit" + tag);
            press(GLFW.GLFW_KEY_ESCAPE);
            steps.addAll(rest);
        });
        click("nav-rules");
        shot("rules" + tag);
        click("add-rule");
        shot("rule-add" + tag);
        click("dd-preset");
        shot("rule-add-dropdown" + tag);
        press(GLFW.GLFW_KEY_ESCAPE);
        press(GLFW.GLFW_KEY_ESCAPE);
        click("edit-rule-0");
        shot("rule-edit" + tag);
        press(GLFW.GLFW_KEY_ESCAPE);
        click("help");
        shot("help" + tag);
        press(GLFW.GLFW_KEY_ESCAPE);
        click("nav-routes");
        shot("routes" + tag);
        then(3, "no add at home", () -> check(find("add-route") == null, "a home router offers no Add on Routes"));
        // The dialog's size is still pictured: a routed router has it.
        then(2, "a routed router", () -> server(player -> role(player, "routed")));
        click("nav-overview");
        click("nav-routes");
        click("add-route");
        shot("route-add" + tag);
        press(GLFW.GLFW_KEY_ESCAPE);
        then(2, "a home router again", () -> server(player -> role(player, "home")));
        click("nav-traffic");
        then(2, "traffic", () -> server(player -> {
        }));
        for (int i = 0; i < 12; i++) {
            then(5, "send traffic", () -> server(player -> {
                var engine = NetworkService.current().engine();
                var target = computers(router(router)).get(DEVICES);
                for (int n = 1; n <= 8; n++) engine.host(n).ping(target.address(), 32);
            }));
        }
        shot("traffic" + tag);
        click("nav-settings");
        shot("settings" + tag);
        click("advanced");
        shot("settings-advanced" + tag);
        click("nav-access");
        click("password-edit");
        shot("password" + tag);
        press(GLFW.GLFW_KEY_ESCAPE);

        // Empty lists and something wrong.
        open(() -> lonely);
        shot("overview-problem" + tag);
        click("nav-devices");
        shot("devices-empty" + tag);
        click("nav-rules");
        shot("rules-empty" + tag);
    }

    /** The Customers page: the rule for devices without service, and giving, changing and taking away service. */
    private void plans() {
        var who = new DeviceAddress[2];
        then(10, "size", () -> resize("1280", "720", "2"));
        then(10, "applied", () -> mc().resizeDisplay());
        then(2, "a fresh router", () -> server(player -> {
            var one = router(router);
            // The rules flows leave a web-only firewall behind, which would drop the pings counted below.
            one.setFirewall(java.util.List.of());
            one.setRules(dev.trunkline.core.service.AccessRules.OPEN);
            one.records().forEach(record -> one.forget(record.device()));
        }));
        open(() -> router);
        click("nav-customers");
        shot("plans-empty");
        then(5, "pick devices", () -> {
            who[0] = device(0);
            who[1] = device(1);
            server(player -> {
                var one = router(router);
                one.change(dev.trunkline.core.addr.DeviceId.parse(who[0].id()), new Change().name("Cafe till"));
                one.change(dev.trunkline.core.addr.DeviceId.parse(who[1].id()), new Change().name("Guest laptop"));
            });
        });
        then(30, "named", () -> {
        });

        click("edit-default");
        click("seg-default", 0.75);
        write("field-portal", "http://isp.craft");
        then(3, "invalid", () -> check(!saveEnabled(), "Save is disabled for a page without https"));
        write("field-portal", "https://isp.craft/buy");
        click("dd-free");
        then(2, "pick a free device", () -> {
            var rest = new ArrayDeque<>(steps);
            steps.clear();
            click("option-" + who[1].address());
            steps.addAll(rest);
        });
        then(5, "valid", () -> check(saveEnabled(), "Save is enabled for a page and a free address"));
        shot("plans-default");
        click("dialog-save");
        noDialog("the default form closes");
        expect("devices without service now reach the sign-in page only", () -> onServer(() -> {
            var plan = router(router).rules();
            return !plan.open() && "https://isp.craft/buy".equals(plan.portal()) && plan.free().size() == 1;
        }));

        click("add-customer");
        click("dd-customer");
        then(2, "pick the device", () -> {
            var rest = new ArrayDeque<>(steps);
            steps.clear();
            click("option-" + who[0].id());
            steps.addAll(rest);
        });
        write("field-name", "Day pass");
        planLimits();
        click("dd-service-data");
        click("option-10000000");
        click("dd-service-speed");
        click("option-10000");
        click("dd-service-ends");
        click("option-1440");
        shot("plan-add");
        click("dialog-save");
        noDialog("the plan form closes");
        expect("the device has the chosen plan", () -> onServer(() -> {
            var record = router(router).record(dev.trunkline.core.addr.DeviceId.parse(who[0].id()));
            return record != null && record.name().equals("Day pass") && record.bytes() == 10_000_000
                    && record.down() == 10_000 && record.ends() > System.currentTimeMillis() + 23 * 3_600_000L;
        }));

        then(2, "more plans and traffic", () -> server(player -> {
            var one = router(router);
            var east = computers(one).subList(0, DEVICES);
            var west = computers(one).get(DEVICES);
            one.change(east.get(2).id(), new Change().name("Old phone"));
            one.change(east.get(2).id(), new Change().ends(System.currentTimeMillis() - 1000));
            one.change(west.id(), new Change().name("Staff").bytes(-1));
            one.change(east.get(3).id(), new Change().name("Small").bytes(3_000));
            var engine = NetworkService.current().engine();
            for (int i = 0; i < 4; i++) {
                for (int n = 1; n <= 30; n++) {
                    var host = engine.host(n);
                    var mine = host.interfaces().getFirst().deviceId();
                    boolean wanted = mine.toString().equals(who[0].id()) || mine.equals(east.get(3).id());
                    if (wanted) host.ping(west.address(), 32);
                }
            }
        }));
        then(40, "traffic moved", () -> {
        });
        expect("the router counted it", () -> onServer(() -> computers(router(router)).stream()
                .filter(d -> router(router).record(d.id()) != null && router(router).record(d.id()).usedUp() > 0)
                .count() >= 2));
        shot("plans-list");

        then(2, "edit", () -> {
            var rest = new ArrayDeque<>(steps);
            steps.clear();
            click("edit-customer-" + who[0].id());
            shot("plan-edit");
            planLimits();
            click("dd-service-data");
            click("option-100000000");
            click("dialog-save");
            noDialog("the edit closes");
            expect("only the data changed", () -> onServer(() -> {
                var record = router(router).record(dev.trunkline.core.addr.DeviceId.parse(who[0].id()));
                return record.bytes() == 100_000_000 && record.down() == 10_000 && record.ends() > 0;
            }));
            // Service is switched off on the second tab of the customer's page.
            click("edit-customer-" + who[0].id());
            planLimits();
            click("toggle-service");
            click("dialog-save");
            expect("the service is taken away", () -> onServer(() -> !router(router)
                    .record(dev.trunkline.core.addr.DeviceId.parse(who[0].id())).service()));
            steps.addAll(rest);
        });
        click("help");
        shot("plans-help");
        press(GLFW.GLFW_KEY_ESCAPE);

        then(10, "small", () -> {
            mc().setScreen(null);
            resize("1280", "960", "4");
        });
        then(10, "applied", () -> mc().resizeDisplay());
        open(() -> router);
        click("nav-customers");
        shot("plans-list_320x240");
        click("edit-default");
        shot("plans-default_320x240");
        press(GLFW.GLFW_KEY_ESCAPE);
        click("add-customer");
        shot("plan-add_320x240");
        press(GLFW.GLFW_KEY_ESCAPE);
    }

    private void readOnlyAndSwitch() {
        then(10, "size", () -> resize("1280", "720", "3"));
        then(10, "applied", () -> mc().resizeDisplay());
        open(() -> foreign);
        then(5, "read-only", () -> {
            boolean operator = onServer(() -> mc().getSingleplayerServer().getPlayerList()
                    .getPlayer(mc().player.getUUID()).hasPermissions(2));
            check(!operator, "the player of the read-only check is no operator");
            check(find("nav-ports") == null && find("fix-show_help") == null,
                    "another player's router offers nothing to change");
        });
        shot("readonly_720p-scale3");
        for (var size : new String[][] { SIZES[1], SIZES[4] }) {
            then(10, "size", () -> resize(size[1], size[2], size[3]));
            then(10, "applied", () -> mc().resizeDisplay());
            open(() -> switchBlock);
            shot("switch-overview_" + size[0]);
            click("nav-settings");
            shot("switch-name_" + size[0]);
        }
        click("rename");
        write("field-name", "Hall switch");
        click("dialog-save");
        expect("the switch is renamed", () -> onServer(() -> "Hall switch".equals(NetworkService.current().engine()
                .node(Positions.node(mc().getSingleplayerServer().overworld(), switchBlock)).attribute("name"))));
    }
}
