package dev.trunkline.shots;

import dev.trunkline.client.phone.CellScreen;
import dev.trunkline.mod.ModContent;
import dev.trunkline.mod.cell.SimCardItem;
import java.io.File;
import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.function.BooleanSupplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Development tool, never shipped. With {@code -Dtrunkline.demolook=DIR} and
 * {@code -Dtrunkline.demolook.world=WORLD} it copies the generated demonstration world into the run folder, opens the
 * copy, photographs it from fixed places and opens a web page on one of its phones.
 */
public final class DemoLook {
    private static final Logger LOG = LoggerFactory.getLogger("trunkline-demolook");

    private record Step(int delay, BooleanSupplier ready, Runnable action, String what) {
    }

    private final ArrayDeque<Step> steps = new ArrayDeque<>();
    private File directory;
    private int waited;
    private boolean started;

    void install() {
        var target = System.getProperty("trunkline.demolook");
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
            var name = "demolook-" + System.currentTimeMillis();
            copy(Path.of(System.getProperty("trunkline.demolook.world")),
                    client.gameDirectory.toPath().resolve("saves").resolve(name));
            script();
            client.createWorldOpenFlows().openWorld(name, () -> {
                LOG.error("The world did not open");
                client.stop();
            });
            return;
        }
        client.setWindowActive(true);
        if (client.player == null || client.level == null || client.getSingleplayerServer() == null) return;
        var step = steps.peek();
        if (step == null || ++waited < step.delay) return;
        try {
            if (!step.ready.getAsBoolean()) {
                if (waited > 1200) {
                    LOG.error("Never ready: {} (screen {})", step.what, client.screen);
                    client.stop();
                }
                return;
            }
            steps.poll();
            waited = 0;
            step.action.run();
        } catch (RuntimeException e) {
            LOG.error("Step failed: {}", step.what, e);
            client.stop();
        }
    }

    private static void copy(Path from, Path to) {
        try (var files = Files.walk(from)) {
            for (var file : files.toList()) {
                var target = to.resolve(from.relativize(file).toString());
                if (Files.isDirectory(file)) Files.createDirectories(target);
                else Files.copy(file, target);
            }
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    private void then(int delay, String what, Runnable action) {
        steps.add(new Step(delay, () -> true, action, what));
    }

    private void await(String what, BooleanSupplier condition) {
        steps.add(new Step(5, condition, () -> {
        }, what));
    }

    private static void server(java.util.function.Consumer<ServerPlayer> action) {
        var server = mc().getSingleplayerServer();
        var id = mc().player.getUUID();
        server.submit(() -> action.accept(server.getPlayerList().getPlayer(id))).join();
    }

    private static void stand(double x, double y, double z, double tx, double ty, double tz) {
        double dx = tx - x, dy = ty - (y + 1.62), dz = tz - z;
        float yaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
        float pitch = (float) Math.toDegrees(-Math.atan2(dy, Math.sqrt(dx * dx + dz * dz)));
        server(player -> {
            player.getAbilities().flying = true;
            player.onUpdateAbilities();
            player.teleportTo(player.serverLevel(), x, y, z, yaw, pitch);
        });
    }

    private void shot(String name) {
        then(15, name, () -> {
            try (var image = Screenshot.takeScreenshot(mc().getMainRenderTarget())) {
                image.writeToFile(new File(directory, name + ".png"));
                LOG.info("Wrote {}", name);
            } catch (IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        });
    }

    /** A picture from the feet position {@code x y z}, looking at {@code tx ty tz}; y 0 is the ground. */
    private void view(String name, double x, double y, double z, double tx, double ty, double tz) {
        then(2, "stand for " + name, () -> stand(x, y - 60, z, tx, ty - 60, tz));
        shot(name);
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

    private void click(String id) {
        await(id, () -> CellTests.find(id) != null);
        then(10, "click " + id, () -> {
            var target = CellTests.find(id);
            CellTests.point(target.x() + target.width() / 2.0, target.y() + target.height() / 2.0);
            CellTests.mouse(GLFW.GLFW_PRESS);
            CellTests.mouse(GLFW.GLFW_RELEASE);
        });
    }

    private static ItemStack take(ServerPlayer player, int slot) {
        var chest = (Container) player.serverLevel().getBlockEntity(new BlockPos(10, -60, -2));
        return chest.getItem(slot).copyWithCount(1);
    }

    private void script() {
        then(40, "window", () -> {
            var window = mc().getWindow();
            double ratio = (double) window.getWidth() / Math.max(1, window.getScreenWidth());
            GLFW.glfwSetWindowSize(window.getWindow(), (int) (1600 / ratio), (int) (900 / ratio));
            mc().options.guiScale().set(2);
            mc().resizeDisplay();
            mc().options.renderDistance().set(8);
            mc().options.hideGui = true;
        });
        // The computers of the world start when their chunks load.
        then(500, "settled", () -> {
        });
        view("01-spawn", 6.5, 0, -5, 6.5, 0.5, 8);
        view("02-start-signs", 6, 1, -6, 6, 0, -2);
        view("03-home-a", 9, 3, 9, 2, 0, 15.5);
        view("04-home-b", -5, 3, 8, -4, 0, 14.5);
        view("05-oaknet", 8, 6, -2, 8, 0, 8);
        view("06-fibre-and-radio", 19, 4, 1, 18, 0, 10);
        view("07-hypernet", 29, 4, -1, 28.5, 0, 7);
        view("08-skylink-site", 45, 6, -3, 45, 0, 8);
        view("09-showroom", 19.5, 6, 12, 19.5, 0, 24);
        view("10-access-points", 13.5, 1, 18, 14.5, 1, 23);
        view("11-lamps-relay-tap", 20.5, 1.5, 17.5, 20.5, 0, 22.5);
        view("12-phone-locker", 26, 1, 18, 26, 0.5, 23);
        view("13-cables", 20, 4, 31, 20, 0, 26.5);
        view("14-rack", 27, 1, 1, 28.5, 0, 3.5);
        view("15-ceiling-ap", 16.5, 0, 20.5, 16.5, 2.3, 23.5);
        view("18-path-screen", 16, 0, 4.5, 16, 1.8, 8);
        view("19-home-a-sign", 6.5, 0, 9.5, 6.5, 0.6, 12.5);
        // A phone with a card from the start chest, on Home A's Wi-Fi.
        then(2, "phone", () -> {
            stand(6.5, -60, 15.5, 6.5, -59, 20);
            server(player -> {
                var phone = take(player, 0);
                var card = take(player, 2);
                SimCardItem.putIn(player, phone, card);
                player.getInventory().clearContent();
                player.getInventory().setItem(player.getInventory().selected, phone);
            });
            mc().options.hideGui = false;
        });
        then(20, "open the phone", () -> mc().gameMode.useItem(mc().player, InteractionHand.MAIN_HAND));
        await("the phone", () -> mc().screen instanceof CellScreen);
        then(200, "joined", () -> {
        });
        shot("16-phone-home");
        click("nav-home");
        click("app-web");
        click("url-box");
        then(5, "address", () -> "harbor.mc".codePoints().forEach(c -> call(mc().keyboardHandler, "charTyped",
                new Class<?>[] { long.class, int.class, int.class }, mc().getWindow().getWindow(), c, 0)));
        then(5, "enter", () -> CellTests.key(GLFW.GLFW_KEY_ENTER));
        then(200, "loaded", () -> {
        });
        then(5, "pointer away", () -> CellTests.point(2, 2));
        shot("17-phone-web");
        then(10, "finish", () -> mc().stop());
    }
}
