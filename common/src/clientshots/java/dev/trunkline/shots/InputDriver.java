package dev.trunkline.shots;

import dev.trunkline.platform.Platform;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.events.ContainerEventHandler;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Development tool, never shipped. With {@code -Dtrunkline.drive=DIR} the window is hidden and the client is
 * driven by command files dropped into DIR. All mouse and keyboard input is fed to the same
 * {@code MouseHandler} and {@code KeyboardHandler} callbacks GLFW calls, so it takes the game's normal path.
 */
public final class InputDriver {
    private static final Logger LOG = LoggerFactory.getLogger("trunkline-drive");

    private Path directory;
    private Path running;
    private final ArrayDeque<String> pending = new ArrayDeque<>();
    private final StringBuilder reply = new StringBuilder();
    private final List<String> messages = new ArrayList<>();
    private final Map<Integer, Integer> releases = new LinkedHashMap<>();
    private int wait;
    private boolean hidden;

    void install() {
        var target = System.getProperty("trunkline.drive");
        if (target == null) return;
        directory = Path.of(target);
        Harness.onMessage((message, overlay) -> messages.add((overlay ? "[actionbar] " : "") + message.getString()));
        Harness.onTick(this::tick);
    }

    private void tick(Minecraft client) {
        if (!hidden) {
            // Hidden, so that the person at this computer keeps their focus and their mouse.
            GLFW.glfwHideWindow(client.getWindow().getWindow());
            client.options.pauseOnLostFocus = false;
            hidden = true;
        }
        client.setWindowActive(true);
        releases.replaceAll((key, ticks) -> ticks - 1);
        for (var entry : List.copyOf(releases.entrySet())) {
            if (entry.getValue() <= 0) {
                releases.remove(entry.getKey());
                input(client, entry.getKey(), GLFW.GLFW_RELEASE);
            }
        }
        if (wait > 0) {
            wait--;
            return;
        }
        try {
            if (running == null) {
                next();
                return;
            }
            while (!pending.isEmpty() && wait == 0) {
                var line = pending.poll();
                try {
                    run(client, line);
                } catch (Exception e) {
                    out("ERROR " + line + ": " + e);
                    LOG.error("Command failed: {}", line, e);
                    pending.clear();
                }
            }
            if (pending.isEmpty() && wait == 0) {
                var done = directory.resolve(running.getFileName().toString().replace(".cmd", ".out"));
                var temporary = directory.resolve("reply.tmp");
                Files.writeString(temporary, reply, StandardCharsets.UTF_8);
                Files.move(temporary, done, StandardCopyOption.ATOMIC_MOVE);
                Files.delete(running);
                running = null;
            }
        } catch (IOException e) {
            LOG.error("Driver failed", e);
        }
    }

    private void next() throws IOException {
        if (!Files.isDirectory(directory)) return;
        try (var files = Files.list(directory)) {
            running = files.filter(f -> f.toString().endsWith(".cmd")).sorted().findFirst().orElse(null);
        }
        if (running == null) return;
        reply.setLength(0);
        Files.readAllLines(running, StandardCharsets.UTF_8).stream().filter(l -> !l.isBlank()).forEach(pending::add);
    }

    private void out(String text) {
        reply.append(text).append('\n');
    }

    // ---- raw input ----

    private static Object call(Object target, String name, Class<?>[] types, Object... args) {
        try {
            Method method = target.getClass().getDeclaredMethod(name, types);
            method.setAccessible(true);
            return method.invoke(target, args);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Object field(Object target, Class<?> owner, String name) {
        try {
            Field field = owner.getDeclaredField(name);
            field.setAccessible(true);
            return field.get(target);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private static final Class<?>[] CURSOR = { long.class, double.class, double.class };

    private static void cursor(Minecraft client, double windowX, double windowY) {
        call(client.mouseHandler, "onMove", CURSOR, client.getWindow().getWindow(), windowX, windowY);
    }

    /** Moves the pointer to a place in GUI coordinates. */
    private static void point(Minecraft client, double x, double y) {
        var window = client.getWindow();
        cursor(client, x * window.getScreenWidth() / window.getGuiScaledWidth(),
                y * window.getScreenHeight() / window.getGuiScaledHeight());
    }

    private static void button(Minecraft client, int button, int action) {
        call(client.mouseHandler, "onPress", new Class<?>[] { long.class, int.class, int.class, int.class },
                client.getWindow().getWindow(), button, action, 0);
    }

    private static void key(Minecraft client, int key, int action, int modifiers) {
        client.keyboardHandler.keyPress(client.getWindow().getWindow(), key, GLFW.glfwGetKeyScancode(key), action,
                modifiers);
    }

    /** Codes below 8 are mouse buttons, the rest keys. */
    private static void input(Minecraft client, int code, int action) {
        if (code < 8) button(client, code, action);
        else key(client, code, action, 0);
    }

    private static int code(String name) throws ReflectiveOperationException {
        return switch (name) {
            case "left" -> GLFW.GLFW_MOUSE_BUTTON_LEFT;
            case "right" -> GLFW.GLFW_MOUSE_BUTTON_RIGHT;
            case "middle" -> GLFW.GLFW_MOUSE_BUTTON_MIDDLE;
            default -> GLFW.class.getField("GLFW_KEY_" + name.toUpperCase(java.util.Locale.ROOT)).getInt(null);
        };
    }

    private static void type(Minecraft client, String text) {
        text.codePoints().forEach(c -> call(client.keyboardHandler, "charTyped",
                new Class<?>[] { long.class, int.class, int.class }, client.getWindow().getWindow(), c, 0));
    }

    private static void click(Minecraft client, double x, double y, int button) {
        point(client, x, y);
        button(client, button, GLFW.GLFW_PRESS);
        button(client, button, GLFW.GLFW_RELEASE);
    }

    // ---- what is on screen ----

    private static void widgets(GuiEventListener listener, List<AbstractWidget> found) {
        if (listener instanceof AbstractWidget widget && widget.visible) found.add(widget);
        if (listener instanceof ContainerEventHandler container) container.children().forEach(c -> widgets(c, found));
    }

    private static List<AbstractWidget> widgets(Minecraft client) {
        var found = new ArrayList<AbstractWidget>();
        if (client.screen != null) client.screen.children().forEach(c -> widgets(c, found));
        return found;
    }

    private static String describe(AbstractWidget w) {
        return w.getClass().getSimpleName() + " '" + w.getMessage().getString() + "' " + w.getX() + "," + w.getY() + " "
                + w.getWidth() + "x" + w.getHeight() + (w.active ? "" : " inactive")
                + (w instanceof EditBox box ? " value='" + box.getValue() + "'" + (box.isFocused() ? " focused" : "") : "");
    }

    private void screen(Minecraft client) {
        var window = client.getWindow();
        out("screen=" + (client.screen == null ? "none" : client.screen.getClass().getSimpleName() + " '"
                + client.screen.getTitle().getString() + "'") + " gui=" + window.getGuiScaledWidth() + "x"
                + window.getGuiScaledHeight() + " scale=" + window.getGuiScale() + " window=" + window.getScreenWidth()
                + "x" + window.getScreenHeight() + " grabbed=" + client.mouseHandler.isMouseGrabbed());
        widgets(client).forEach(w -> out("  " + describe(w)));
    }

    private void state(Minecraft client) {
        var player = client.player;
        if (player == null) {
            out("no player; screen=" + (client.screen == null ? "none" : client.screen.getClass().getSimpleName()));
            return;
        }
        var hit = client.hitResult;
        var target = hit instanceof BlockHitResult block && hit.getType() == HitResult.Type.BLOCK
                ? block.getBlockPos().toShortString() + " " + client.level.getBlockState(block.getBlockPos())
                        + " face=" + block.getDirection()
                : String.valueOf(hit == null ? null : hit.getType());
        out(String.format("pos=%.2f,%.2f,%.2f yaw=%.1f pitch=%.1f mode=%s held=%s slot=%d fps=%d", player.getX(),
                player.getY(), player.getZ(), player.getYRot(), player.getXRot(), client.gameMode.getPlayerMode(),
                player.getMainHandItem(), player.getInventory().selected, client.getFps()));
        out("target=" + target);
    }

    private void slots(Minecraft client) {
        if (!(client.screen instanceof AbstractContainerScreen<?> screen)) {
            out("not a container screen");
            return;
        }
        int left = (int) field(screen, AbstractContainerScreen.class, "leftPos");
        int top = (int) field(screen, AbstractContainerScreen.class, "topPos");
        for (var slot : screen.getMenu().slots) {
            if (slot.getItem().isEmpty()) continue;
            var lines = slot.getItem().getTooltipLines(net.minecraft.world.item.Item.TooltipContext.of(client.level),
                    client.player, TooltipFlag.Default.NORMAL).stream().map(c -> c.getString()).toList();
            out("slot " + slot.index + " at " + (left + slot.x + 8) + "," + (top + slot.y + 8) + " " + slot.getItem()
                    + " tooltip=" + lines);
        }
    }

    /** Finds a place in the open chat where clicking runs a command containing the given text. */
    private void clickChat(Minecraft client, String wanted) {
        if (!(client.screen instanceof ChatScreen)) throw new IllegalStateException("chat is not open");
        var window = client.getWindow();
        var chat = client.gui.getChat();
        // Newest first: from the bottom of the chat upwards.
        for (int y = window.getGuiScaledHeight() - 30; y > 0; y -= 2) {
            for (int x = 2; x < window.getGuiScaledWidth(); x += 3) {
                var style = chat.getClickedComponentStyleAt(x, y);
                ClickEvent event = style == null ? null : style.getClickEvent();
                if (event != null && event.getValue().contains(wanted)) {
                    out("clicking " + x + "," + y + " -> " + event.getValue());
                    click(client, x + 3, y, GLFW.GLFW_MOUSE_BUTTON_LEFT);
                    return;
                }
            }
        }
        out("NOT FOUND in chat: " + wanted);
    }

    /** The text of the ComputerCraft terminal on screen. */
    private void terminal(Minecraft client) throws ReflectiveOperationException {
        Object screen = client.screen;
        if (screen == null) throw new IllegalStateException("no screen");
        for (Class<?> type = screen.getClass(); type != null; type = type.getSuperclass()) {
            for (var field : type.getDeclaredFields()) {
                if (!field.getType().getSimpleName().endsWith("Terminal")) continue;
                field.setAccessible(true);
                Object terminal = field.get(screen);
                int height = (int) terminal.getClass().getMethod("getHeight").invoke(terminal);
                for (int i = 0; i < height; i++) {
                    out(String.format("%2d|%s", i + 1, terminal.getClass().getMethod("getLine", int.class)
                            .invoke(terminal, i)));
                }
                out("cursor=" + terminal.getClass().getMethod("getCursorX").invoke(terminal) + ","
                        + terminal.getClass().getMethod("getCursorY").invoke(terminal));
                return;
            }
        }
        out("no terminal on this screen");
    }

    private void signs(Minecraft client, int radius) {
        var origin = client.player.blockPosition();
        for (var pos : net.minecraft.core.BlockPos.betweenClosed(origin.offset(-radius, -4, -radius),
                origin.offset(radius, 6, radius))) {
            if (!(client.level.getBlockEntity(pos) instanceof SignBlockEntity sign)) continue;
            var lines = new ArrayList<String>();
            for (var line : sign.getFrontText().getMessages(false)) {
                lines.add(line.getString() + " (" + client.font.width(line) + "px)");
            }
            out("sign " + pos.toShortString() + " " + lines + " max=" + sign.getMaxTextLineWidth() + "px");
        }
    }

    // ---- commands ----

    private void run(Minecraft client, String line) throws Exception {
        var parts = line.split(" ", 2);
        var rest = parts.length > 1 ? parts[1] : "";
        var args = rest.split(" ");
        switch (parts[0]) {
            case "wait" -> wait = Integer.parseInt(rest);
            case "screen" -> screen(client);
            case "state" -> state(client);
            case "move" -> point(client, Double.parseDouble(args[0]), Double.parseDouble(args[1]));
            case "click" -> click(client, Double.parseDouble(args[0]), Double.parseDouble(args[1]),
                    args.length > 2 ? code(args[2]) : 0);
            case "clickw" -> {
                // clickw N label: the N-th (from 0) visible widget whose label is exactly this.
                var split = rest.split(" ", 2);
                int index = Integer.parseInt(split[0]);
                var matches = widgets(client).stream().filter(w -> w.getMessage().getString().equals(split[1])).toList();
                if (matches.size() <= index) throw new IllegalStateException("no widget '" + split[1] + "'");
                var w = matches.get(index);
                out("clicking " + describe(w));
                click(client, w.getX() + w.getWidth() / 2.0, w.getY() + w.getHeight() / 2.0, 0);
            }
            case "scroll" -> call(client.mouseHandler, "onScroll", CURSOR, client.getWindow().getWindow(), 0.0,
                    Double.parseDouble(rest));
            case "press" -> {
                // press KEY [ticks] [mods]
                int code = code(args[0]);
                int modifiers = args.length > 2 ? Integer.parseInt(args[2]) : 0;
                if (args.length > 1 && !args[1].equals("0")) {
                    input(client, code, GLFW.GLFW_PRESS);
                    releases.put(code, Integer.parseInt(args[1]));
                } else if (code < 8) {
                    button(client, code, GLFW.GLFW_PRESS);
                    button(client, code, GLFW.GLFW_RELEASE);
                } else {
                    key(client, code, GLFW.GLFW_PRESS, modifiers);
                    key(client, code, GLFW.GLFW_RELEASE, modifiers);
                }
            }
            case "down" -> input(client, code(rest), GLFW.GLFW_PRESS);
            case "up" -> input(client, code(rest), GLFW.GLFW_RELEASE);
            case "type" -> type(client, rest);
            case "turn" -> {
                // Relative mouse movement in degrees; at default sensitivity one unit is 0.15 degrees.
                var mouse = client.mouseHandler;
                if (!mouse.isMouseGrabbed()) throw new IllegalStateException("the mouse is not grabbed");
                cursor(client, mouse.xpos() + Double.parseDouble(args[0]) / 0.15,
                        mouse.ypos() + Double.parseDouble(args[1]) / 0.15);
            }
            case "lookat" -> {
                var player = client.player;
                double dx = Double.parseDouble(args[0]) - player.getX(), dz = Double.parseDouble(args[2]) - player.getZ();
                double dy = Double.parseDouble(args[1]) - player.getEyeY();
                double yaw = Math.toDegrees(Math.atan2(-dx, dz));
                double pitch = Math.toDegrees(-Math.atan2(dy, Math.sqrt(dx * dx + dz * dz)));
                double turn = net.minecraft.util.Mth.wrapDegrees(yaw - player.getYRot());
                run(client, "turn " + turn + " " + (pitch - player.getXRot()));
                wait = 3;
            }
            case "chat" -> {
                int count = rest.isEmpty() ? 15 : Integer.parseInt(rest);
                messages.subList(Math.max(0, messages.size() - count), messages.size()).forEach(m -> out("  " + m));
            }
            case "clearchat" -> {
                messages.clear();
                client.gui.getChat().clearMessages(false);
            }
            case "clickchat" -> clickChat(client, rest);
            case "slots" -> slots(client);
            case "tab" -> {
                // Where the creative tab with this name is drawn.
                if (!(client.screen instanceof CreativeModeInventoryScreen screen)) {
                    throw new IllegalStateException("not the creative screen");
                }
                for (var tab : net.minecraft.world.item.CreativeModeTabs.tabs()) {
                    if (!tab.getDisplayName().getString().equals(rest)) continue;
                    int left = (int) field(screen, AbstractContainerScreen.class, "leftPos");
                    int top = (int) field(screen, AbstractContainerScreen.class, "topPos");
                    int x = left + (int) call(screen, "getTabX", new Class<?>[] { tab.getClass() }, tab) + 13;
                    int y = top + (int) call(screen, "getTabY", new Class<?>[] { tab.getClass() }, tab) + 16;
                    out("tab " + rest + " at " + x + "," + y + " " + Harness.creativePage(screen, tab));
                }
            }
            case "term" -> terminal(client);
            case "signs" -> signs(client, Integer.parseInt(rest));
            case "shot" -> {
                try (var image = Screenshot.takeScreenshot(client.getMainRenderTarget())) {
                    image.writeToFile(directory.resolve(rest + ".png").toFile());
                }
                out("shot " + rest);
            }
            case "scale" -> {
                client.options.guiScale().set(Integer.parseInt(rest));
                client.resizeDisplay();
            }
            case "size" -> GLFW.glfwSetWindowSize(client.getWindow().getWindow(), Integer.parseInt(args[0]),
                    Integer.parseInt(args[1]));
            case "hidegui" -> client.options.hideGui = Boolean.parseBoolean(rest);
            case "voice" -> {
                // VoiceProbe implements the voice mod's interface, so it must not be loaded without the mod.
                if (!Platform.get().isModLoaded("voicechat")) out("voice mod absent");
                else if (args[0].equals("status")) out(VoiceProbe.status());
                else if (args[0].equals("send")) VoiceProbe.send(Integer.parseInt(args[1]));
                else if (args[0].equals("received")) out(VoiceProbe.received());
                else VoiceProbe.reset();
            }
            // F3+T asks GLFW whether F3 is really held, which a scripted key cannot make true.
            case "reload" -> client.reloadResourcePacks();
            case "reconnect" -> {
                // reconnect HOST:PORT: leave the server as the menu's Disconnect does, then join it again.
                if (client.level != null) client.level.disconnect();
                client.disconnect(new TitleScreen());
                ConnectScreen.startConnecting(new TitleScreen(), client, ServerAddress.parseString(rest),
                        new ServerData("test", rest, ServerData.Type.OTHER), false, null);
            }
            // The wiki's pictures (scripts/wiki_pictures.py).
            case "wiki" -> WikiShots.run(client, directory, rest, this::out);
            case "quit" -> client.stop();
            default -> throw new IllegalArgumentException("unknown command");
        }
    }
}
