package dev.trunkline.shots;

import dev.trunkline.client.locked.LockedScreen;
import dev.trunkline.mod.ModContent;
import dev.trunkline.mod.gui.LockedPackets;
import io.wispforest.owo.ui.core.Component;
import io.wispforest.owo.ui.core.ParentComponent;
import java.io.File;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Difficulty;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Development tool, never shipped. With {@code -Dtrunkline.lockcheck=DIR} it gives every device which can have a
 * password one through its own screen (or the command, where the screen has no way), locks it, uses the block,
 * types a wrong and the right password, removes it again, writes a line for each step and quits.
 */
public final class LockCheck {
    private static final Logger LOG = LoggerFactory.getLogger("trunkline-lockcheck");
    private static final String SECRET = "correct horse";

    /** {@code pages}: what is clicked to reach the password; empty where the screen cannot set one. */
    private record Device(String name, Block block, String[] pages) {
    }

    private record Step(int delay, BooleanSupplier ready, Runnable action, String what) {
    }

    private final ArrayDeque<ArrayDeque<Step>> groups = new ArrayDeque<>();
    private ArrayDeque<Step> building = new ArrayDeque<>();
    private final List<String> results = new ArrayList<>();
    private File directory;
    private String device = "setup";
    private int waited;
    private int failures;
    private boolean started;
    private BlockPos base;

    void install() {
        var target = System.getProperty("trunkline.lockcheck");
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
        var group = groups.peek();
        if (group == null) return;
        var step = group.peek();
        if (step == null) {
            groups.poll();
            return;
        }
        if (++waited < step.delay) return;
        try {
            if (!step.ready.getAsBoolean()) {
                if (waited > 140) {
                    check(false, "never ready: " + step.what + " (screen " + screenName() + ")");
                    group.clear();
                    waited = 0;
                }
                return;
            }
            group.poll();
            waited = 0;
            step.action.run();
        } catch (RuntimeException e) {
            LOG.error("Step failed: {}", step.what, e);
            check(false, step.what + ": " + e);
            group.clear();
            waited = 0;
        }
    }

    private void createWorld(Minecraft client) {
        client.options.pauseOnLostFocus = false;
        client.getTutorial().setStep(net.minecraft.client.tutorial.TutorialSteps.NONE);
        var settings = new LevelSettings("trunkline-lockcheck-" + System.currentTimeMillis(), GameType.CREATIVE, false,
                Difficulty.PEACEFUL, false, new GameRules(), WorldDataConfiguration.DEFAULT);
        client.createWorldOpenFlows().createFreshLevel(settings.levelName(), settings,
                new WorldOptions(1L, false, false), registries -> registries.registryOrThrow(Registries.WORLD_PRESET)
                        .getHolderOrThrow(WorldPresets.FLAT).value().createWorldDimensions(),
                client.screen);
    }

    private void then(int delay, String what, Runnable action) {
        building.add(new Step(delay, () -> true, action, what));
    }

    private void await(String what, BooleanSupplier condition, Runnable then) {
        building.add(new Step(3, condition, then, what));
    }

    private void check(boolean ok, String what) {
        if (!ok) failures++;
        var line = (ok ? "PASS " : "FAIL ") + device + ": " + what;
        results.add(line);
        LOG.info("{}", line);
    }

    private static void server(java.util.function.Consumer<ServerPlayer> action) {
        var server = mc().getSingleplayerServer();
        var id = mc().player.getUUID();
        server.submit(() -> action.accept(server.getPlayerList().getPlayer(id))).join();
    }

    private static boolean noMenu() {
        var server = mc().getSingleplayerServer();
        var id = mc().player.getUUID();
        return server.submit(() -> {
            var player = server.getPlayerList().getPlayer(id);
            return player.containerMenu == player.inventoryMenu;
        }).join();
    }

    // ---- the screen ----

    private static String screenName() {
        return mc().screen == null ? "none" : mc().screen.getClass().getSimpleName();
    }

    private static Object field(Object target, String name) {
        for (Class<?> type = target.getClass(); type != null; type = type.getSuperclass()) {
            try {
                Field field = type.getDeclaredField(name);
                field.setAccessible(true);
                return field.get(target);
            } catch (NoSuchFieldException e) {
                // A field of a parent class.
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            }
        }
        return null;
    }

    private static Component find(String id) {
        Screen screen = mc().screen;
        if (screen == null) return null;
        return field(screen, "uiAdapter") instanceof io.wispforest.owo.ui.core.OwoUIAdapter<?> adapter
                ? ((ParentComponent) adapter.rootComponent).childById(Component.class, id) : null;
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

    private void click(String id) {
        await(id, () -> find(id) != null, () -> {
        });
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

    private void write(String id, String text) {
        click(id);
        then(2, "erase", () -> {
            key(GLFW.GLFW_KEY_END);
            for (int i = 0; i < 70; i++) key(GLFW.GLFW_KEY_BACKSPACE);
        });
        then(3, "type into " + id, () -> text.codePoints().forEach(c -> call(mc().keyboardHandler, "charTyped",
                new Class<?>[] { long.class, int.class, int.class }, mc().getWindow().getWindow(), c, 0)));
    }

    private static void resize(int width, int height, int scale) {
        var window = mc().getWindow();
        double ratio = window.getScreenWidth() == 0 ? 1 : (double) window.getWidth() / window.getScreenWidth();
        GLFW.glfwSetWindowSize(window.getWindow(), (int) (width / ratio), (int) (height / ratio));
        mc().options.guiScale().set(scale);
        mc().resizeDisplay();
    }

    // ---- the flow ----

    private void use(BlockPos pos) {
        then(6, "close", () -> {
            if (mc().screen != null) mc().screen.onClose();
        });
        then(8, "stand", () -> server(player -> player.teleportTo(player.serverLevel(), pos.getX() + 0.5,
                pos.getY(), pos.getZ() - 1.5, 0, 25)));
        then(12, "use the block", () -> mc().gameMode.useItemOn(mc().player, InteractionHand.MAIN_HAND,
                new BlockHitResult(Vec3.atCenterOf(pos).relative(Direction.NORTH, 0.4), Direction.NORTH, pos, false)));
    }

    private static boolean deviceScreen() {
        return mc().screen != null && !(mc().screen instanceof LockedScreen);
    }

    private static LockedPackets.Locked lockedState() {
        return mc().screen instanceof LockedScreen s ? (LockedPackets.Locked) field(s, "state") : null;
    }

    /** A check made after the screen has had time to settle. */
    private void expect(String what, BooleanSupplier condition) {
        building.add(new Step(4, () -> waited > 60 || condition.getAsBoolean(), () -> {
            boolean ok = condition.getAsBoolean();
            check(ok, what + (ok ? "" : " (screen " + screenName() + ")"));
        }, what));
    }

    private static String at(BlockPos pos) {
        return pos.getX() + " " + pos.getY() + " " + pos.getZ();
    }

    private static void command(String command) {
        mc().player.connection.sendCommand(command);
    }

    private void flow(Device d, int index) {
        building = new ArrayDeque<>();
        var mine = building;
        groups.add(mine);
        then(2, "begin", () -> device = d.name());
        var pos = new BlockPos[1];
        then(2, "place", () -> {
            pos[0] = base.offset(index * 3 - 21, 0, 4);
            server(player -> {
                var level = player.serverLevel();
                level.setBlockAndUpdate(pos[0].below(), Blocks.STONE.defaultBlockState());
                player.teleportTo(level, pos[0].getX() + 0.5, pos[0].getY(), pos[0].getZ() - 1.5, 0, 25);
                var stack = new ItemStack(d.block());
                var hit = new BlockHitResult(Vec3.atCenterOf(pos[0].below()).add(0, 0.5, 0), Direction.UP,
                        pos[0].below(), false);
                ((BlockItem) stack.getItem()).place(new BlockPlaceContext(player, InteractionHand.MAIN_HAND, stack,
                        hit));
            });
        });
        // The network sees the block.
        then(20, "placed", () -> {
        });
        // The position is only known when the steps run, so the rest are queued from here.
        then(1, "queue", () -> {
            building = mine;
            var rest = new ArrayDeque<>(mine);
            mine.clear();
            body(d, pos[0]);
            building.addAll(rest);
        });
    }

    private void body(Device d, BlockPos pos) {
        boolean ui = d.pages().length > 0;
        boolean locker = d.name().equals("locker");
        boolean phone = d.name().equals("desk phone");
        use(pos);
        expect("opens without a password", LockCheck::deviceScreen);
        if (locker) click("owner-page");
        if (d.name().equals("rack")) {
            // A rack is not a node of the network, so it has nowhere to keep a password.
            results.add("NOTE rack: cannot have a password, on its screen or by command");
            then(2, "close", () -> mc().setScreen(null));
            then(5, "command", () -> command("trunkline password set " + at(pos) + " " + SECRET));
            then(10, "refused", () -> {
            });
            use(pos);
            expect("the refused command leaves it open", LockCheck::deviceScreen);
            return;
        }
        if (ui) {
            for (var page : d.pages()) click(page);
            if (locker) {
                write("password", SECRET);
                click("set-password");
            } else if (phone) {
                write("device-password", SECRET);
                click("set-password");
            } else {
                click("password-edit");
                write("field-password", SECRET);
                click("dialog-save");
            }
            expect("password set on the screen, lock-now offered", () -> find("lock-now") != null);
            click("lock-now");
            if (locker) {
                expect("lock now brings the keypad",
                        () -> mc().screen instanceof dev.trunkline.client.locker.KeypadScreen);
            } else {
                expect("lock now brings the lock screen", () -> mc().screen instanceof LockedScreen);
            }
        } else {
            results.add("NOTE " + d.name() + ": its screen has no way to set a password; set by /trunkline password");
            then(2, "close", () -> mc().setScreen(null));
            then(5, "command", () -> command("trunkline password set " + at(pos) + " " + SECRET));
            then(10, "set", () -> {
            });
            if (d.name().equals("fax")) {
                // The fax machine has Lock now on its setup page, after the password was typed.
                use(pos);
                await("lock screen", () -> lockedState() != null, () -> {
                });
                write("password", SECRET);
                click("unlock");
                await("fax screen", () -> mc().screen instanceof dev.trunkline.client.fax.FaxScreen, () -> {
                });
                then(5, "setup page", () -> ((dev.trunkline.client.fax.FaxScreen) mc().screen).show("setup"));
                click("lock-now");
                expect("lock now brings the lock screen", () -> mc().screen instanceof LockedScreen);
            } else {
                results.add("NOTE " + d.name() + ": no Lock now button");
            }
        }
        use(pos);
        if (locker) click("owner-page");
        expect("using the block shows only the lock screen", () -> lockedState() != null && noMenu()
                && find("password-edit") == null && find("set-password") == null);
        write("password", "wrong horse");
        click("unlock");
        expect("wrong password is refused with a message", () -> lockedState() != null
                && "wrong".equals(lockedState().message())
                && net.minecraft.client.resources.language.I18n.exists("gui.trunkline.locked.wrong"));
        if (d.name().equals("router")) {
            then(2, "small window", () -> resize(854, 480, 2));
            then(30, "picture", () -> {
                point(0, 0);
                try (var image = Screenshot.takeScreenshot(mc().getMainRenderTarget())) {
                    image.writeToFile(new File(directory, "locked-427x240.png"));
                    results.add("NOTE picture at " + mc().getWindow().getGuiScaledWidth() + "x"
                            + mc().getWindow().getGuiScaledHeight());
                } catch (IOException e) {
                    throw new java.io.UncheckedIOException(e);
                }
            });
            then(5, "large window", () -> resize(1280, 720, 2));
            then(20, "resized", () -> {
            });
        }
        write("password", SECRET);
        click("unlock");
        expect("right password opens the device's screen", LockCheck::deviceScreen);
        if (ui) {
            for (var page : d.pages()) click(page);
            if (locker || phone) {
                click("remove-password");
                click(phone ? "sheet-yes" : "dialog-save");
            } else {
                click("password-remove");
                click("dialog-save");
            }
            expect("password removed on the screen", () -> find("lock-now") == null && deviceScreen());
        } else {
            then(2, "close", () -> mc().setScreen(null));
            then(5, "command", () -> command("trunkline password clear " + at(pos)));
            then(10, "cleared", () -> {
            });
        }
        use(pos);
        expect("after removal the block opens directly", LockCheck::deviceScreen);
        if (locker) {
            click("owner-page");
            expect("Manage opens the owner page at once", () -> find("nav-password") != null);
        }
    }

    private void script() {
        var devices = new ArrayList<Device>();
        String[] access = { "nav-access" };
        String[] settings = { "nav-settings" };
        String[] none = {};
        devices.add(new Device("router", ModContent.ROUTER, access));
        devices.add(new Device("switch", ModContent.NETWORK_SWITCH, access));
        devices.add(new Device("access point", ModContent.ACCESS_POINT, settings));
        devices.add(new Device("tower", ModContent.RADIO_TOWER, settings));
        devices.add(new Device("relay", ModContent.NETWORK_RELAY, settings));
        devices.add(new Device("tap", ModContent.CABLE_TAP, settings));
        devices.add(new Device("backbone", ModContent.BACKBONE_TERMINAL, settings));
        devices.add(new Device("registry", ModContent.REGISTRY_NODE, settings));
        devices.add(new Device("interface", ModContent.NETWORK_INTERFACE, settings));
        devices.add(new Device("locker", ModContent.LOCKER, new String[] { "nav-password" }));
        devices.add(new Device("desk phone", ModContent.PHONE, new String[] { "tab-setup", "open-password" }));
        devices.add(new Device("rack", ModContent.SERVER_RACK, none));
        devices.add(new Device("fax", ModContent.FAX_MACHINE, none));
        var only = System.getProperty("trunkline.lockcheck.only");
        building = new ArrayDeque<>();
        groups.add(building);
        then(60, "window", () -> {
            resize(1280, 720, 2);
            base = mc().player.blockPosition();
            server(player -> {
                player.getAbilities().flying = false;
                player.onUpdateAbilities();
            });
        });
        then(20, "ready", () -> {
        });
        for (int i = 0; i < devices.size(); i++) {
            if (only == null || List.of(only.split(",")).contains(devices.get(i).name())) flow(devices.get(i), i);
        }
        building = new ArrayDeque<>();
        groups.add(building);
        then(10, "finish", () -> {
            results.add("Lock checks: " + results.stream().filter(r -> r.startsWith("PASS")).count() + " passed, "
                    + failures + " failed");
            try {
                Files.write(new File(directory, "results.txt").toPath(), results);
            } catch (IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
            mc().stop();
        });
    }
}
