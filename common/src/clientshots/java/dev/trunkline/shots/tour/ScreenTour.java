package dev.trunkline.shots.tour;

import dev.trunkline.client.ui.KitScreen;
import dev.trunkline.client.ui.Widget;
import dev.trunkline.mod.gui.phone.CallViews;
import dev.trunkline.mod.gui.phone.PhoneView;
import dev.trunkline.mod.gui.phone.page.PageView;
import dev.trunkline.shots.Harness;
import io.wispforest.owo.ui.core.Component;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.Difficulty;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Development tool, never shipped. With {@code -Dtrunkline.tour=DIR} it fills every screen with made-up views,
 * opens every page, presses every control which opens something, shows every error message, and measures each of
 * these with {@link LayoutCheck} at every window size. It writes problems.txt and pictures into DIR and quits.
 * {@code -Dtrunkline.tour.sizes=427x240@4,...} and {@code -Dtrunkline.tour.only=text} narrow it down;
 * A size ending {@code @0} is in window pixels, at the automatic GUI scale. {@code -Dtrunkline.tour.pictures=427x240@4} says at which sizes pictures are taken.
 */
public final class ScreenTour {
    private static final Logger LOG = LoggerFactory.getLogger("trunkline-tour");
    private static final String PHONE_PACKAGE = "dev.trunkline.client.phone.";
    private static final String SCREEN_PACKAGE = "dev.trunkline.client.screen.";
    /** GUI width x height @ GUI scale: the window is that many pixels times the scale. */
    private static final String SIZES = "427x240@4,756x465@4,320x240@4,854x480@2,570x320@3,1512x930@2,"
            + "1008x620@3,320x240@2,640x360@2";

    private record State(String name, Supplier<Screen> open, boolean crawl) {
    }

    private final List<State> states = new ArrayList<>();
    private final ArrayDeque<Runnable> steps = new ArrayDeque<>();
    private final Map<String, Set<String>> problems = new LinkedHashMap<>();
    private final Set<String> seen = new LinkedHashSet<>();
    private File directory;
    private int wait;
    private boolean started;
    private int measured;
    /** Draw calls of each pictured state, and which screens were rebuilt because a counter moved. */
    private final List<String> drawn = new ArrayList<>();

    public void install() {
        var target = System.getProperty("trunkline.tour");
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
            var settings = new LevelSettings("trunkline-tour-" + System.currentTimeMillis(), GameType.CREATIVE,
                    false, Difficulty.PEACEFUL, false, new GameRules(), WorldDataConfiguration.DEFAULT);
            client.createWorldOpenFlows().createFreshLevel(settings.levelName(), settings,
                    new WorldOptions(1L, false, false), registries -> registries
                            .registryOrThrow(Registries.WORLD_PRESET).getHolderOrThrow(WorldPresets.FLAT).value()
                            .createWorldDimensions(), client.screen);
            return;
        }
        client.setWindowActive(true);
        if (client.player == null || client.level == null || client.getSingleplayerServer() == null) return;
        if (states.isEmpty()) {
            script();
            wait = 40;
        }
        if (wait > 0) {
            wait--;
            return;
        }
        var step = steps.poll();
        if (step == null) return;
        try {
            step.run();
        } catch (RuntimeException e) {
            LOG.error("Tour step failed", e);
            problem("tour", "?", "a step failed: " + e);
        }
    }

    // ---- the plan ----

    /** Nothing behind a screen may move, so that two runs give the same pictures. */
    private void still() {
        mc().options.cloudStatus().set(net.minecraft.client.CloudStatus.OFF);
        // The spawn point differs from run to run, and the hand shows the run's random player.
        mc().options.hideGui = true;
        var server = mc().getSingleplayerServer();
        server.execute(() -> {
            var player = server.getPlayerList().getPlayers().getFirst();
            player.teleportTo(player.serverLevel(), 0.5, -60, 0.5, 0, 0);
            for (var command : List.of("gamerule doDaylightCycle false", "gamerule doWeatherCycle false",
                    "gamerule doMobSpawning false", "time set noon", "kill @e[type=!player]")) {
                server.getCommands().performPrefixedCommand(server.createCommandSourceStack(), command);
            }
        });
    }

    private void script() {
        still();
        big();
        phone();
        desk();
        fax();
        devices();
        moved();
        sites();
        var only = System.getProperty("trunkline.tour.only", "");
        if (!only.isEmpty()) states.removeIf(s -> !java.util.Arrays.stream(only.split(",")).anyMatch(s.name::contains));
        var pictured = List.of(System.getProperty("trunkline.tour.pictures", "427x240@4,1512x930@2,320x240@2")
                .split(","));
        for (var size : System.getProperty("trunkline.tour.sizes", SIZES).split(",")) {
            // Twice: the game refuses a scale which the old, smaller window had no room for.
            steps.add(() -> resize(size));
            steps.add(() -> resize(size));
            steps.add(() -> measure(size));
            steps.add(() -> readable(size));
            if (pictured.contains(size)) steps.add(() -> pictures(size));
        }
        lamps();
        steps.add(this::report);
    }

    private void resize(String size) {
        mc().setScreen(null);
        var parts = size.split("[x@]");
        int scale = Integer.parseInt(parts[2]);
        var window = mc().getWindow();
        mc().options.guiScale().set(scale);
        double density = (double) window.getWidth() / window.getScreenWidth();
        // Scale 0 is the automatic one; the numbers are then the window's own pixels.
        int each = Math.max(1, scale);
        window.setWindowed((int) Math.round(Integer.parseInt(parts[0]) * each / density),
                (int) Math.round(Integer.parseInt(parts[1]) * each / density));
        mc().resizeDisplay();
        wait = 30;
    }

    private Screen open(State state) {
        mc().setScreen(null);
        note("", false);
        var screen = state.open.get();
        return screen;
    }

    private void problem(String state, String size, String what) {
        // The same control at the same fault is one problem, however many sizes show it.
        problems.computeIfAbsent(state + " | " + what, k -> new LinkedHashSet<>()).add(size);
    }

    private void measureNow(String name, String size) {
        var screen = mc().screen;
        if (screen == null) return;
        measured++;
        seen.add(name);
        // An error which only just appeared must be on screen; in a list it may be further down.
        boolean wanted = java.util.stream.Stream.of("error", "refused", "problem", "failed", "call ended")
                .anyMatch(name::contains);
        for (var what : LayoutCheck.check(screen)) {
            if (wanted || !what.startsWith("error out of view")) problem(name, size, what);
        }
    }

    private void measure(String size) {
        var window = mc().getWindow();
        LOG.info("size {}: window {}x{} pixels, GUI {}x{} at scale {}", size, window.getWidth(), window.getHeight(),
                window.getGuiScaledWidth(), window.getGuiScaledHeight(), window.getGuiScale());
        if (!size.endsWith("@0") && !size.startsWith(window.getGuiScaledWidth() + "x"
                + window.getGuiScaledHeight() + "@")) {
            problem("window", size, "the window could not be made this size: " + window.getGuiScaledWidth() + "x"
                    + window.getGuiScaledHeight());
        }
        int done = 0;
        for (var state : states) {
            // One long step: say that it is going on.
            if (done++ % 25 == 0) LOG.info("measuring {} of {}", done, states.size());
            try {
                open(state);
                measureNow(state.name, size);
                if (state.crawl) crawl(state, size);
            } catch (RuntimeException e) {
                LOG.error("State {} failed", state.name, e);
                problem(state.name, size, "failed: " + e);
            }
        }
    }

    private static String mark(Screen screen) {
        if (screen == null) return "";
        var out = screen.getClass().getSimpleName();
        if (Reflect.has(screen, "sheet")) {
            out += " " + Reflect.<Object>call(screen, "pageName") + " " + (Reflect.get(screen, "sheet") != null);
            for (var field : List.of("phoneTab", "tab")) {
                if (Reflect.has(screen, field)) out += " " + Reflect.<Object>get(screen, field);
            }
        }
        if (screen instanceof KitScreen kit) {
            out += " " + kit.page() + " " + (kit.dialog() != null) + " " + kit.popupOpen();
        }
        return out;
    }

    private static List<String> controls(Screen screen) {
        var root = LayoutCheck.root(screen);
        var all = new ArrayList<Component>();
        root.collectDescendants(all);
        return all.stream().filter(c -> c instanceof Widget w && w.enabled() && w.id() != null
                && !w.id().contains("copy") && !w.id().equals("close")).map(Component::id).distinct().toList();
    }

    /** Presses each control on a fresh screen and measures what that opens: sheets, dialogs, lists, pages. */
    private void crawl(State state, String size) {
        var first = open(state);
        var before = mark(first);
        var opened = new java.util.HashSet<String>();
        for (var id : controls(first)) {
            var screen = open(state);
            var control = LayoutCheck.root(screen).childById(Component.class, id);
            if (!(control instanceof Widget)) continue;
            Reflect.<Object>call(control, "press", 1.0, 1.0);
            var after = mc().screen;
            if (after == null || after.getClass() != screen.getClass()) continue;
            var now = mark(after);
            if (now.equals(before) || !opened.add(now)) continue;
            measureNow(state.name + " > " + id, size);
        }
    }

    private void pictures(String size) {
        var queue = new ArrayDeque<Runnable>();
        var shown = new java.util.HashMap<String, Integer>();
        // Measuring a whole size is one long step; let frames be drawn again before the first picture.
        queue.add(() -> wait = 40);
        // At the narrow size, the device screens and web pages are enough.
        var narrow = size.startsWith("320x");
        int number = 0;
        for (var state : states) {
            if (narrow && !state.name.matches("(router|switch|cell web|cell phone|desk).*")) continue;
            int at = number++;
            if (at % 25 == 0) queue.add(() -> LOG.info("picture {} at {}", at, size));
            // Every message as a toast is measured; a few of each page are enough to look at.
            int word = state.name.indexOf(" gui.trunkline.");
            if (word >= 0 && shown.merge(state.name.substring(0, word), 1, Integer::sum) > 2) continue;
            queue.add(() -> {
                // No pointer over the page and no banners left over from another state.
                Reflect.set(mc().mouseHandler, "xpos", 0.0);
                Reflect.set(mc().mouseHandler, "ypos", 0.0);
                if (!state.name.contains("banner")) dev.trunkline.client.ui.Notices.clear();
                open(state);
                wait = 3;
            });
            queue.add(() -> Screenshot.grab(mc().gameDirectory, "tour.png", mc().getMainRenderTarget(), m -> {
            }));
            queue.add(() -> save(size.replace('@', '-') + "/" + state.name.replaceAll("[^a-zA-Z0-9.-]+", "_")));
        }
        var rest = new ArrayList<>(steps);
        steps.clear();
        steps.addAll(queue);
        steps.addAll(rest);
    }

    private void save(String name) {
        drawn.add(name + "\t" + dev.trunkline.shots.DrawCount.screen()
                + "\t" + dev.trunkline.shots.DrawCount.screenMeasures());
        var file = new File(directory, name + ".png");
        file.getParentFile().mkdirs();
        try (var image = Screenshot.takeScreenshot(mc().getMainRenderTarget())) {
            image.writeToFile(file);
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
        new File(mc().gameDirectory, "screenshots/tour.png").delete();
    }

    private void report() {
        try {
            Files.write(new File(directory, "draws.txt").toPath(), drawn);
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
        var lines = new ArrayList<String>();
        lines.add("states " + states.size() + ", states measured (with what they open) " + seen.size()
                + ", measurements " + measured + ", problems " + problems.size());
        problems.forEach((what, sizes) -> lines.add(what + "  [" + String.join(" ", sizes) + "]"));
        lines.add("");
        lines.add("MEASURED:");
        lines.addAll(seen);
        try {
            Files.write(new File(directory, "problems.txt").toPath(), lines);
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
        LOG.info("TOUR DONE: {}", lines.getFirst());
        mc().stop();
    }

    /** A full screenful of web page: long linked paragraphs and a large picture. */
    private void big() {
        add("cell web big", false, () -> {
            var spans = new ArrayList<PhoneView.SpanRow>();
            for (int i = 0; i < 12; i++) {
                spans.add(new PhoneView.SpanRow("The quick goose gathers eggs for the town market. ", ""));
                spans.add(new PhoneView.SpanRow("Read the whole notice here ", "/n" + i));
            }
            var text = new ArrayList<String>();
            var fg = new ArrayList<String>();
            var bg = new ArrayList<String>();
            for (int row = 0; row < 19; row++) {
                var t = new StringBuilder();
                var f = new StringBuilder();
                var b = new StringBuilder();
                for (int col = 0; col < 51; col++) {
                    t.append((char) (129 + (row * 7 + col * 3) % 30));
                    f.append("0123456789abcdef".charAt((col + row) % 16));
                    b.append("0123456789abcdef".charAt((col / 3 + row) % 16));
                }
                text.add(t.toString());
                fg.add(f.toString());
                bg.add(b.toString());
            }
            var blocks = List.of(
                    new PhoneView.BlockRow("IMAGE", List.of(), List.of(), 51, text, fg, bg, 0, 0),
                    new PhoneView.BlockRow("TEXT", spans, List.of(), 0, List.of(), List.of(), List.of(), 0, 0));
            var web = new PhoneView.WebRow(Data.URL, "Big", "", 200, false, true, true, blocks, List.of(), "",
                    List.of(), 1, List.of(new PhoneView.TabRow(1, "Big", Data.URL, true)), List.of(), "");
            return go(cell(with(c -> c.web = web).view(), null), "web", "");
        });
    }

    /** The router and switch screens after the server sent a view in which only the counters moved. */
    private void moved() {
        for (var page : List.of("overview", "devices", "customers", "traffic", "settings")) {
            add("router moved " + page, false, () -> {
                var screen = (KitScreen) net("RouterGui", Data.router(true, true));
                mc().setScreen(screen);
                screen.show(page);
                return moved(screen, "router " + page, Data.moved(Data.router(true, true)));
            });
        }
        add("switch moved overview", false, () -> {
            var screen = (KitScreen) net("SwitchGui", Data.swtch(true));
            mc().setScreen(screen);
            return moved(screen, "switch overview", Data.moved(Data.swtch(true)));
        });
    }

    private Screen moved(Screen screen, String name, Object next) {
        var before = Reflect.<io.wispforest.owo.ui.container.FlowLayout>get(screen, "body").children().getFirst();
        Reflect.<Object>call(screen, "update", next);
        var after = Reflect.<io.wispforest.owo.ui.container.FlowLayout>get(screen, "body").children().getFirst();
        drawn.add("REBUILT " + name + "\t" + (before != after));
        return screen;
    }

    /**
     * Devices with their lights on steadily, turned every way, stacked and boxed in, pictured from three sides by day
     * and by night. They are set without telling the mod, so that nothing changes their lights.
     */
    private void lamps() {
        steps.add(() -> {
            mc().setScreen(null);
            mc().options.hideGui = true;
            var server = mc().getSingleplayerServer();
            server.execute(() -> scene(server.getPlayerList().getPlayer(mc().player.getUUID())));
            wait = 20;
        });
        double[][] views = { { 0.5, 3.2, 0.2 }, { -7.5, 3.2, 8.5 }, { 8.5, 3.2, 8.5 }, { 0.5, 5.5, 13.5 } };
        for (var time : List.of("noon", "midnight")) {
            for (int i = 0; i < views.length; i++) {
                var view = views[i];
                int number = i;
                steps.add(() -> {
                    var server = mc().getSingleplayerServer();
                    server.execute(() -> {
                        server.getCommands().performPrefixedCommand(server.createCommandSourceStack(),
                                "time set " + time);
                        stand(server.getPlayerList().getPlayer(mc().player.getUUID()), view);
                    });
                    wait = 60;
                });
                steps.add(() -> Screenshot.grab(mc().gameDirectory, "tour.png", mc().getMainRenderTarget(), m -> {
                }));
                steps.add(() -> save("lamps/" + time + "-" + number));
            }
        }
    }

    private net.minecraft.core.BlockPos scene;

    private void scene(net.minecraft.server.level.ServerPlayer player) {
        var level = player.serverLevel();
        scene = player.blockPosition();
        var all = dev.trunkline.mod.ModContent.blocks().stream()
                .filter(b -> b.defaultBlockState().hasProperty(dev.trunkline.mod.block.Lights.PROPERTY)).toList();
        // A row with a gap between each, and a second turned another way.
        for (int i = 0; i < all.size(); i++) {
            int x = -all.size() + 1 + i * 2;
            set(level, scene.offset(x, 0, 5), lit(all.get(i).defaultBlockState(), i));
            set(level, scene.offset(x, 0, 8), lit(all.get(i).defaultBlockState(), i + 1));
            // Stacked, so that a face is against another device.
            set(level, scene.offset(x, 1, 8), lit(all.get(i).defaultBlockState(), i + 2));
        }
        // Boxed in: stone beside and behind; glass beside, which hides nothing.
        for (int i = 0; i < all.size(); i++) {
            int x = -all.size() + 1 + i * 2;
            set(level, scene.offset(x, 0, 11), lit(all.get(i).defaultBlockState(), i));
            set(level, scene.offset(x + 1, 0, 11), (i % 2 == 0 ? net.minecraft.world.level.block.Blocks.STONE
                    : net.minecraft.world.level.block.Blocks.GLASS).defaultBlockState());
            set(level, scene.offset(x, 0, 12), net.minecraft.world.level.block.Blocks.STONE.defaultBlockState());
        }
    }

    private static net.minecraft.world.level.block.state.BlockState lit(
            net.minecraft.world.level.block.state.BlockState state, int turn) {
        var out = state.setValue(dev.trunkline.mod.block.Lights.PROPERTY, dev.trunkline.mod.block.Lights.IDLE);
        for (var property : out.getProperties()) {
            if (property instanceof net.minecraft.world.level.block.state.properties.DirectionProperty facing) {
                var values = List.copyOf(facing.getPossibleValues());
                out = out.setValue(facing, values.get(turn % values.size()));
            }
        }
        return out;
    }

    private static void set(net.minecraft.server.level.ServerLevel level, net.minecraft.core.BlockPos pos,
            net.minecraft.world.level.block.state.BlockState state) {
        level.setBlock(pos, state, net.minecraft.world.level.block.Block.UPDATE_CLIENTS
                | net.minecraft.world.level.block.Block.UPDATE_KNOWN_SHAPE);
    }

    private void stand(net.minecraft.server.level.ServerPlayer player, double[] view) {
        double x = scene.getX() + view[0], y = scene.getY() + view[1], z = scene.getZ() + view[2];
        double dx = scene.getX() + 0.5 - x, dy = scene.getY() + 0.5 - (y + 1.62), dz = scene.getZ() + 8.5 - z;
        player.getAbilities().flying = true;
        player.onUpdateAbilities();
        player.teleportTo(player.serverLevel(), x, y, z, (float) Math.toDegrees(Math.atan2(-dx, dz)),
                (float) Math.toDegrees(-Math.atan2(dy, Math.sqrt(dx * dx + dz * dz))));
    }

    private void add(String name, boolean crawl, Supplier<Screen> open) {
        states.add(new State(name, open, crawl));
    }

    /** Every language key which starts so, as the words the game shows for it. */
    private static List<String> keys(String prefix) {
        try (var in = dev.trunkline.mod.ModContent.class.getResourceAsStream("/assets/trunkline/lang/en_us.json")) {
            var words = com.google.gson.JsonParser
                    .parseReader(new java.io.InputStreamReader(in, java.nio.charset.StandardCharsets.UTF_8));
            return words.getAsJsonObject().keySet().stream().filter(k -> k.startsWith(prefix)).sorted().toList();
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    private static List<String> codes(String prefix) {
        return keys(prefix).stream().map(k -> k.substring(prefix.length())).filter(c -> !c.contains(".")).toList();
    }

    private static net.minecraft.network.chat.Component said(String key) {
        return net.minecraft.network.chat.Component.translatable(key, Data.NAME, Data.NAME, Data.NAME);
    }

    // ---- cellphone ----

    private static Screen cell(PhoneView view, Object setup) {
        Reflect.<Object>call(type(PHONE_PACKAGE + "CellScreen"), "forget");
        if (setup != null) {
            Reflect.<Map<String, Object>>statics(PHONE_PACKAGE + "SetupPages", "VIEWS").put(Data.PHONE, setup);
        }
        Screen screen = Reflect.make(PHONE_PACKAGE + "CellScreen", view);
        mc().setScreen(screen);
        return screen;
    }

    private static Class<?> type(String name) {
        try {
            return Class.forName(name);
        } catch (ClassNotFoundException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Screen go(Screen screen, String page, String arg) {
        Reflect.<Object>call(screen, "go", page, arg);
        return screen;
    }

    private void cellPage(String name, boolean crawl, Supplier<Data.Cell> cell, String page, String arg,
            Object setup) {
        add("cell " + name, crawl, () -> {
            var screen = cell(cell.get().view(), setup);
            return page.isEmpty() ? screen : go(screen, page, arg);
        });
    }

    /** A page with the sections which are sent on their own. */
    private void sectionPage(String name, boolean crawl, Supplier<Data.Cell> cell, String page, String arg,
            PageView... sections) {
        add("cell " + name, crawl, () -> {
            var screen = cell(cell.get().view(), null);
            for (var section : sections) {
                Reflect.<Object>call(type(PHONE_PACKAGE + "PageViews"), "put", Data.PHONE, section);
            }
            if (page.isEmpty()) Reflect.<Object>call(screen, "rebuildBody");
            else go(screen, page, arg);
            return screen;
        });
    }

    /** Apps, SIM, suggestions and what the Print page is sent besides. */
    private void sections() {
        sectionPage("home apps", true, Data.Cell::new, "", "", Data.apps(true, false, false));
        sectionPage("apps", true, Data.Cell::new, "apps", "", Data.apps(true, true, true));
        sectionPage("apps empty", true, Data.Cell::new, "apps", "", Data.apps(false, false, false));
        sectionPage("apps loading", false, Data.Cell::new, "apps", "");
        sectionPage("app", true, Data.Cell::new, "app", "app0", Data.apps(true, false, false));
        sectionPage("app new owner", true, Data.Cell::new, "app", "app1", Data.apps(true, false, false));
        sectionPage("app gone", false, Data.Cell::new, "app", "nothing", Data.apps(true, false, false));
        add("cell app offer", true, () -> {
            var screen = go(cell(with(c -> c.web = Data.page(true, false, "")).view(), null), "web", "");
            var offer = Data.apps(false, true, false);
            Reflect.<Object>call(type(PHONE_PACKAGE + "PageViews"), "put", Data.PHONE, offer);
            Reflect.<Object>call(screen, "pageArrived", offer);
            return screen;
        });
        for (var code : codes("gui.trunkline.cell.apps.error.")) {
            sectionPage("apps problem " + code, false, Data.Cell::new, "apps", "", Data.appsProblem(code));
        }


        sectionPage("sim none", true, Data.Cell::new, "sim", "", Data.sim(false, false, "none", "", ""));
        sectionPage("sim to insert", true, Data.Cell::new, "sim", "", Data.sim(false, true, "none", "", ""));
        sectionPage("sim blank move", true, Data.Cell::new, "sim", "",
                Data.sim(true, false, "blank", Data.NUMBER, ""));
        sectionPage("sim blank", true, () -> with(c -> c.number = ""), "sim", "",
                Data.sim(true, false, "blank", "", ""));
        for (var state : List.of("active", "replaced", "offline")) {
            sectionPage("sim " + state, true, Data.Cell::new, "sim", "", Data.sim(true, false, state, "", ""));
        }
        for (var code : codes("gui.trunkline.cell.sim.error.")) {
            sectionPage("sim problem " + code, false, Data.Cell::new, "sim", "",
                    Data.sim(true, false, "blank", "", code));
        }
        sectionPage("settings with sim", false, Data.Cell::new, "settings", "",
                Data.sim(true, false, "active", "", ""), Data.suggest(true));

        sectionPage("web start suggestions", true, () -> with(c -> c.web = Data.startPage(true)), "web", "",
                Data.suggest(true));
        sectionPage("web start first time", true, () -> with(c -> {
            c.full = false;
            c.web = Data.startPage(false);
        }), "web", "", Data.suggest(false));
        sectionPage("suggest", true, Data.Cell::new, "suggest", "", Data.suggest(true));
        sectionPage("suggest none", true, Data.Cell::new, "suggest", "", Data.suggest(false));

    }

    /** A page of a full phone and of an empty one. */
    private void both(String page, String arg) {
        cellPage(page, true, Data.Cell::new, page, arg, Data.setup("", ""));
        cellPage(page + " empty", true, () -> {
            var c = new Data.Cell();
            c.full = false;
            return c;
        }, page, arg, Data.setup("", ""));
    }

    private Data.Cell with(java.util.function.Consumer<Data.Cell> change) {
        var c = new Data.Cell();
        change.accept(c);
        return c;
    }

    private void phone() {
        both("", "");
        cellPage("home unset", true, () -> with(c -> c.number = ""), "", "", null);
        cellPage("home no signal", true, () -> with(c -> {
            c.number = "";
            c.signal = 0;
        }), "", "", null);
        cellPage("home plan", true, () -> with(c -> c.plan = Data.URL), "", "", null);
        for (var page : List.of("messages", "contacts", "bookmarks", "trusted", "calls", "networks",
                "settings", "number", "manual", "sound", "wallpaper", "about", "pin", "search",
                "guide", "tabs", "compose", "phone")) {
            both(page, "");
        }
        both("text", "1 " + Data.ADDRESS);
        both("edit", "0");
        both("edit", "1");
        both("bookmark", "1");
        both("join", "n0\n" + Data.SSID);
        for (var topic : List.of("signal", "number", "text", "call", "calls", "quiet", "web", "search", "setup",
                "padlock", "site", "exchange")) {
            cellPage("guide " + topic, false, Data.Cell::new, "guide", topic, null);
        }
        cellPage("pin set", true, () -> with(c -> c.pin = true), "pin", "", null);
        cellPage("networks by hand", true, () -> with(c -> c.manual = true), "networks", "", null);

        for (var code : codes("gui.trunkline.cell.signup.")) {
            cellPage("getnumber " + code, false, () -> with(c -> {
                c.number = "";
                c.signup = code;
            }), "getnumber", "", null);
        }
        cellPage("getnumber", true, () -> with(c -> {
            c.number = "";
            c.carrier = "";
        }), "getnumber", "", null);
        cellPage("getnumber done", true, Data.Cell::new, "getnumber", "", null);

        cellPage("web start", true, () -> with(c -> c.web = Data.startPage(true)), "web", "", Data.setup("", ""));
        cellPage("web start empty", true, () -> with(c -> {
            c.full = false;
            c.web = Data.startPage(false);
        }), "web", "", null);
        cellPage("web page", true, () -> with(c -> c.web = Data.page(true, false, "")), "web", "", null);
        cellPage("web plain", true, () -> with(c -> c.web = Data.page(false, false, "")), "web", "", null);
        cellPage("web loading", false, () -> with(c -> c.web = Data.page(false, true, "")), "web", "", null);
        cellPage("web error", true, () -> with(c -> c.web = Data.page(false, false, "timeout")), "web", "", null);
        cellPage("web tabs", true, () -> with(c -> c.web = Data.page(true, false, "")), "tabs", "", null);

        for (var phase : List.of("ready", "looking", "taking", "done", "failed", "")) {
            cellPage("setup " + phase, true, () -> with(c -> c.pin = phase.equals("ready")), "setup", "",
                    Data.setup(phase, phase.equals("failed") ? "limit" : ""));
        }
        for (var code : codes("gui.trunkline.cell.phoneset.error.")) {
            cellPage("setup error " + code, false, Data.Cell::new, "setup", "", Data.setup("failed", code));
            cellPage("setup ready error " + code, false, Data.Cell::new, "setup", "", Data.setup("ready", code));
        }

        sections();
        calls();
        sheetsAndNotes();
        confirmAndPin();
        toasts("cell", "gui.trunkline.cell.error.", "gui.trunkline.cell.toast.", "gui.trunkline.cell.signup.",
                "gui.trunkline.cell.apps.error.",
                "gui.trunkline.cell.sim.error.");
    }

    private Map<String, CallViews.CallsRow> callRows() {
        var members = Data.many(7, i -> new CallViews.MemberRow(Data.NAME, i % 2 == 0));
        var menu = Data.many(9, i -> new PhoneView.OptionRow(String.valueOf(i + 1),
                "Orders, returns and everything else about " + Data.NAME));
        var one = Data.line("call-1", "active", false, false, false, false, List.of(), -1, List.of(), "");
        var rows = new LinkedHashMap<String, CallViews.CallsRow>();
        rows.put("plain", new CallViews.CallsRow(List.of(one), List.of(), ""));
        rows.put("two", new CallViews.CallsRow(List.of(one,
                Data.line("call-2", "active", true, false, false, false, List.of(), -1, List.of(), "")), List.of(),
                Data.NAME));
        rows.put("waiting", new CallViews.CallsRow(List.of(one,
                Data.line("call-2", "ringing_in", false, true, false, false, List.of(), -1, List.of(), "")),
                List.of(), ""));
        rows.put("member", new CallViews.CallsRow(List.of(
                Data.line("call-1", "active", true, false, true, false, members, -1, List.of(), "connecting")),
                List.of(), Data.NAME));
        rows.put("host", new CallViews.CallsRow(Data.many(5, i -> Data.line("call-" + (i + 1), "active", false, false,
                true, true, List.of(), -1, List.of(), "")), List.of(), ""));
        rows.put("queue", new CallViews.CallsRow(List.of(
                Data.line("call-1", "active", false, false, false, false, List.of(), 12, menu, "")), List.of(), ""));
        rows.put("handover", new CallViews.CallsRow(List.of(one), List.of(new CallViews.OfferRow("o1", "handover",
                "call-1", Data.ADDRESS, Data.ADDRESS, false, "call-3")), ""));
        rows.put("refer", new CallViews.CallsRow(List.of(one), List.of(new CallViews.OfferRow("o2", "refer",
                "call-1", Data.ADDRESS, Data.ADDRESS, true, "")), ""));
        return rows;
    }

    private void calls() {
        for (var entry : callRows().entrySet()) {
            cellPage("call " + entry.getKey(), true, () -> with(c -> {
                c.call = Data.call("active", true, true, "");
                c.calls = entry.getValue();
            }), "", "", null);
        }
        cellPage("call incoming", true, () -> with(c -> c.call = Data.call("ringing_in", false, false, "")), "", "",
                null);
        cellPage("call incoming proved", true, () -> with(c -> c.call = Data.call("ringing_in", false, true, "")), "",
                "", null);
        cellPage("call dialing", true, () -> with(c -> c.call = Data.call("dialing", true, true, "")), "", "", null);
        for (var code : codes("gui.trunkline.cell.reason.")) {
            cellPage("call ended " + code, false, () -> with(c -> c.call = Data.call("ended", true, true, code)), "",
                    "", null);
        }
    }

    private void sheetsAndNotes() {
        for (var key : keys("gui.trunkline.cell.help.")) {
            add("cell sheet " + key, false, () -> {
                var screen = go(cell(new Data.Cell().view(), null), "settings", "");
                Reflect.<Object>call(screen, "note", said(key));
                return screen;
            });
        }
        add("cell banners", false, () -> {
            var screen = cell(new Data.Cell().view(), null);
            dev.trunkline.client.ui.Notices.clear();
            for (var kind : List.of("text", "network", "notice")) {
                dev.trunkline.client.ui.Notices.push(Data.PHONE, kind, kind, dev.trunkline.client.ui.Icon.PENCIL,
                        net.minecraft.network.chat.Component.literal(Data.NAME),
                        net.minecraft.network.chat.Component.literal(Data.TEXT));
            }
            return screen;
        });
    }

    /** Every message which can come back, as a toast over the pages it can appear on. */
    private void toasts(String where, String... prefixes) {
        var all = new ArrayList<String>();
        for (var prefix : prefixes) all.addAll(keys(prefix).stream().filter(k -> I18n.exists(k)).toList());
        List<Map.Entry<String, Supplier<Screen>>> pages = where.equals("cell")
                ? List.of(Map.entry("home", () -> cell(new Data.Cell().view(), null)),
                        Map.entry("texts", () -> go(cell(new Data.Cell().view(), null), "messages", "")),
                        Map.entry("keypad", () -> go(cell(new Data.Cell().view(), null), "phone", "")),
                        Map.entry("edit", () -> go(cell(new Data.Cell().view(), null), "edit", "1")))
                : List.of(Map.entry("keypad", () -> deskAt("keypad", "5550100", "", false)),
                        Map.entry("setup", () -> deskAt("setup", "5550100", "", false)),
                        Map.entry("setup unnumbered", () -> deskAt("setup", "", "", false)),
                        Map.entry("form", () -> deskAt("setup", "5550100", "", true)));
        for (var page : pages) {
            for (var key : all) {
                add(where + " toast on " + page.getKey() + " " + key, false, () -> {
                    var screen = page.getValue().get();
                    Reflect.<Object>call(screen, "toast", said(key), false, null);
                    return screen;
                });
            }
        }
    }

    /**
     * With {@code -Dtrunkline.tour.sites=DIR}: real pages of websites in the phone's browser. Each file holds the
     * address without its scheme, the status, then the HTML as the server sent it. Three screenfuls of each.
     */
    private void sites() {
        var folder = System.getProperty("trunkline.tour.sites", "");
        if (folder.isEmpty()) return;
        var files = new File(folder).listFiles();
        if (files == null) throw new IllegalStateException("no pages in " + folder);
        java.util.Arrays.sort(files);
        for (var file : files) {
            String[] parts;
            try {
                parts = Files.readString(file.toPath(), java.nio.charset.StandardCharsets.ISO_8859_1).split("\n", 3);
            } catch (IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
            var url = dev.trunkline.mod.cell.web.WebUrl.parse("https://" + parts[0]);
            var parsed = dev.trunkline.mod.cell.web.HtmlParser.parse(parts[2], url);
            var page = new dev.trunkline.mod.cell.web.WebPage(url.toString(), Integer.parseInt(parts[1].strip()),
                    parsed.title().isEmpty() ? url.host() : parsed.title(), null, parsed.blocks(), parsed.forms());
            var web = new dev.trunkline.mod.cell.CellService.Web(page, url.toString(), false, true, false, 1,
                    List.of(), List.of(), "");
            PhoneView.WebRow row = Reflect.call(dev.trunkline.mod.gui.phone.PhoneScreens.class, "web", web,
                    List.of(), List.of());
            for (int screenful = 0; screenful < 3; screenful++) {
                int at = screenful;
                add("site " + file.getName() + " " + screenful, false, () -> {
                    var screen = go(cell(with(c -> c.web = row).view(), null), "web", "");
                    if (at > 0) scrollDown(screen, at);
                    return screen;
                });
            }
        }
    }

    private static void scrollDown(Screen screen, int screenfuls) {
        io.wispforest.owo.ui.container.ScrollContainer<?> scroll = Reflect.get(screen, "scroll");
        // The page is laid out on the next frame; the offset is clamped to what there is then.
        double to = screenfuls * Math.max(1, scroll.height() - 12);
        to = Math.min(to, (int) Reflect.get(scroll, "maxScroll"));
        Reflect.set(scroll, "scrollOffset", to);
        Reflect.set(scroll, "currentScrollPosition", to);
    }

    private static Screen typed(Screen screen, String digits) {
        for (char digit : digits.toCharArray()) screen.charTyped(digit, 0);
        return screen;
    }

    private void confirmAndPin() {
        for (var state : List.of("loading", "ready", "sending", "failed")) {
            add("cell confirm " + state, state.equals("ready"),
                    () -> go(cell(with(c -> c.confirm = state).view(), null), "confirm", "c1"));
        }
        add("cell confirm pin sheet", false, () -> {
            var screen = go(cell(with(c -> {
                c.confirm = "ready";
                c.pin = true;
            }).view(), null), "confirm", "c1");
            Reflect.<Object>call(Reflect.get(screen, "confirmPage"), "yes", true);
            return screen;
        });
        add("cell pin step old", false, () -> go(cell(with(c -> c.pin = true).view(), null), "pin", ""));
        add("cell pin step new", false, () -> typed(go(cell(new Data.Cell().view(), null), "pin", ""),
                "482"));
        add("cell pin step again", false, () -> {
            var screen = go(cell(new Data.Cell().view(), null), "pin", "");
            Reflect.<Object>call(screen, "pinStep", "again");
            return screen;
        });
    }

    // ---- writing: the text must be seen in its box ----

    private static void banner() {
        dev.trunkline.client.ui.Notices.clear();
        dev.trunkline.client.ui.Notices.push(Data.PHONE, "text", "x", dev.trunkline.client.ui.Icon.PENCIL,
                net.minecraft.network.chat.Component.literal(Data.NAME),
                net.minecraft.network.chat.Component.literal(Data.TEXT));
    }

    /** A line of text which must be on screen, in the screen's own units. */
    private record Line(String what, int x, int y, int width, int height) {
    }

    private static List<Line> linesOf(Screen screen) {
        var all = new ArrayList<Component>();
        LayoutCheck.root(screen).collectDescendants(all);
        var out = new ArrayList<Line>();
        for (var one : all) {
            int top = 0, bottom = screen.height;
            for (var parent = one.parent(); parent != null; parent = parent.parent()) {
                if (parent instanceof io.wispforest.owo.ui.container.ScrollContainer<?> area) {
                    top = Math.max(top, area.y());
                    // While there is more below, the foot of the page is shaded on purpose.
                    boolean more = (int) Reflect.get(area, "maxScroll")
                            - ((Number) Reflect.get(area, "scrollOffset")).doubleValue() > 1;
                    bottom = Math.min(bottom, area.y() + area.height() - (more ? 12 : 0));
                }
            }
            if (one instanceof io.wispforest.owo.ui.component.TextAreaComponent area) {
                double scrolled = ((Number) Reflect.get(area, "scrollAmount")).doubleValue();
                var words = area.getValue().split("\n");
                for (int i = 0; i < words.length; i++) {
                    int y = (int) (area.y() + 4 + 9 * i - scrolled);
                    if (words[i].isEmpty() || y < Math.max(top, area.y() + 1)
                            || y + 8 > Math.min(bottom, area.y() + area.height() - 1)) continue;
                    out.add(new Line(one.id() + " line " + (i + 1), area.x() + 1, y, area.width() - 8, 8));
                }
            } else if (one instanceof io.wispforest.owo.ui.component.TextBoxComponent box && !box.getValue().isEmpty()
                    && box.y() >= top && box.y() + 8 <= bottom) {
                out.add(new Line(String.valueOf(box.id()), box.x(), box.y(), box.width(), 8));
            }
        }
        return out;
    }

    /** On a small phone the message box starts below the fold: it is scrolled to, as a player would. */
    private static void bringUp(Screen screen) {
        var all = new ArrayList<Component>();
        LayoutCheck.root(screen).collectDescendants(all);
        for (var one : all) {
            if (!(one instanceof io.wispforest.owo.ui.component.TextAreaComponent)) continue;
            for (var parent = one.parent(); parent != null; parent = parent.parent()) {
                if (parent instanceof io.wispforest.owo.ui.container.ScrollContainer<?> area) {
                    area.scrollTo(one);
                    // At once: a page still gliding would move away from where the lines were looked for.
                    Reflect.set(area, "currentScrollPosition", (double) Reflect.get(area, "scrollOffset"));
                    break;
                }
            }
        }
    }

    private static void empty(Screen screen) {
        var all = new ArrayList<Component>();
        LayoutCheck.root(screen).collectDescendants(all);
        for (var one : all) {
            if (one instanceof io.wispforest.owo.ui.component.TextAreaComponent area) area.setValue("");
            if (one instanceof io.wispforest.owo.ui.component.TextBoxComponent box) box.setValue("");
        }
    }

    private static int[] pixels(List<Line> lines, double unit) {
        try (var image = Screenshot.takeScreenshot(mc().getMainRenderTarget())) {
            var out = new ArrayList<Integer>();
            for (var line : lines) {
                for (int y = (int) (line.y * unit); y < (int) ((line.y + line.height) * unit); y++) {
                    for (int x = (int) (line.x * unit); x < (int) ((line.x + line.width) * unit); x++) {
                        out.add(x >= 0 && y >= 0 && x < image.getWidth() && y < image.getHeight()
                                ? image.getPixelRGBA(x, y) : 0);
                    }
                }
                out.add(null);
            }
            return out.stream().mapToInt(p -> p == null ? 1 : p | 0xFF000000).toArray();
        }
    }

    /**
     * Draws each written page with its text and again without: a line whose pixels are the same both times is
     * not in front of its box.
     */
    private void readable(String size) {
        var queue = new ArrayDeque<Runnable>();
        for (var state : states) {
            if (!state.name.startsWith("cell write")) continue;
            var lines = new ArrayList<Line>();
            var before = new int[1][];
            var unit = new double[1];
            queue.add(() -> {
                dev.trunkline.client.ui.Notices.clear();
                Reflect.set(mc().mouseHandler, "xpos", 0.0);
                Reflect.set(mc().mouseHandler, "ypos", 0.0);
                open(state);
                wait = 6;
            });
            queue.add(() -> {
                var screen = mc().screen;
                dev.trunkline.client.ui.Notices.clear();
                bringUp(screen);
                wait = 3;
            });
            queue.add(() -> {
                var screen = mc().screen;
                lines.addAll(linesOf(screen));
                unit[0] = Reflect.<Float>get(screen, "zoom") * mc().getWindow().getGuiScale();
                wait = 3;
            });
            queue.add(() -> {
                before[0] = pixels(lines, unit[0]);
                empty(mc().screen);
                wait = 6;
            });
            queue.add(() -> {
                var after = pixels(lines, unit[0]);
                if (lines.isEmpty()) problem(state.name, size, "no line of text to look for");
                int at = 0;
                for (var line : lines) {
                    int changed = 0;
                    for (; at < after.length && after[at] != 1; at++) {
                        if (after[at] != before[0][at]) changed++;
                    }
                    at++;
                    if (changed < 10) problem(state.name, size, "text not visible in its box: " + line.what);
                }
                measured++;
                LOG.info("{} at {}: {} lines of text looked for", state.name, size, lines.size());
            });
        }
        var rest = new ArrayList<>(steps);
        steps.clear();
        steps.addAll(queue);
        steps.addAll(rest);
    }

    // ---- desk phone ----

    private static Screen deskScreen(dev.trunkline.mod.gui.phone.DeskView view) {
        Screen screen = Reflect.make(PHONE_PACKAGE + "DeskPhoneScreen", view);
        mc().setScreen(screen);
        return screen;
    }

    private static Screen deskAt(String tab, String number, String signup, boolean form) {
        var screen = deskScreen(Data.desk(true, number, signup, PhoneView.CallRow.NONE, CallViews.CallsRow.NONE,
                true));
        Reflect.set(screen, "tab", tab);
        Reflect.<Object>call(screen, "navigate");
        if (form) {
            var edit = LayoutCheck.root(screen).childById(Component.class, "edit-number");
            Reflect.<Object>call(edit, "press", 1.0, 1.0);
        }
        return screen;
    }

    /**
     * What the status light of the device at {@link Data#POS} is saying ("" for nothing). The screen's own
     * questions are put off, so that the empty place in the world cannot answer over it.
     */
    private static void note(String key, boolean fault) {
        var note = key.isEmpty() ? null
                : new dev.trunkline.mod.net.NotePackets.Note(Data.POS, fault, key, List.of(), "", true);
        Reflect.setStatic("dev.trunkline.client.ui.DeviceNote", "last", note);
        Reflect.setStatic("dev.trunkline.client.ui.DeviceNote", "wait", Integer.MAX_VALUE);
    }

    /** The longest sentences, so that a page which fits with them fits with any. */
    private static final String DESK_NOTE = "gui.trunkline.light.phone_unreachable";
    private static final String FAX_NOTE = "gui.trunkline.light.fax_output";

    /** Every state so far of this device once more, with the sentence above the page. */
    private void noted(String prefix, String key) {
        for (var state : List.copyOf(states)) {
            if (!state.name.startsWith(prefix) || state.name.contains(" toast ") || state.name.contains(" notice ")
                    || state.name.contains(" reason ") || state.name.equals("fax page")) continue;
            add(state.name + " noted", state.crawl, () -> {
                note(key, true);
                return state.open.get();
            });
        }
    }

    private void desk() {
        for (var tab : List.of("keypad", "recents", "setup")) {
            for (boolean full : new boolean[] { true, false }) {
                for (boolean numbered : new boolean[] { true, false }) {
                    add("desk " + tab + (full ? "" : " empty") + (numbered ? "" : " unnumbered"), true, () -> {
                        var screen = deskScreen(Data.desk(true, numbered ? "5550100" : "", "",
                                PhoneView.CallRow.NONE, CallViews.CallsRow.NONE, full));
                        Reflect.set(screen, "tab", tab);
                        Reflect.<Object>call(screen, "navigate");
                        return screen;
                    });
                }
            }
        }
        add("desk setup others", true, () -> {
            var screen = deskScreen(Data.desk(false, "5550100", "", PhoneView.CallRow.NONE, CallViews.CallsRow.NONE,
                    true));
            Reflect.set(screen, "tab", "setup");
            Reflect.<Object>call(screen, "navigate");
            return screen;
        });
        add("desk setup long number", true, () -> deskAt("setup", Data.NUMBER, "", false));
        add("desk form", true, () -> deskAt("setup", "5550100", "", true));
        add("desk form more", false, () -> {
            var screen = deskAt("setup", "5550100", "", true);
            var more = LayoutCheck.root(screen).childById(Component.class, "more-options");
            if (more != null) Reflect.<Object>call(more, "press", 1.0, 1.0);
            return screen;
        });
        add("desk setup asking", false, () -> deskAt("setup", "", "pending", false));
        for (var code : codes("gui.trunkline.cell.signup.")) {
            add("desk setup error " + code, false, () -> deskAt("setup", "", code, false));
        }
        for (var entry : callRows().entrySet()) {
            add("desk call " + entry.getKey(), true, () -> deskScreen(Data.desk(true, "5550100", "",
                    Data.call("active", true, true, ""), entry.getValue(), true)));
        }
        for (var choice : List.of("transfer", "add-person")) {
            add("desk call sheet " + choice, false, () -> {
                var screen = deskScreen(Data.desk(true, "5550100", "", Data.call("active", true, true, ""),
                        callRows().get("plain"), true));
                for (var id : List.of("call-more", choice)) {
                    var control = LayoutCheck.root(screen).childById(Component.class, id);
                    if (control != null) Reflect.<Object>call(control, "press", 1.0, 1.0);
                }
                return screen;
            });
        }
        add("desk password", true, () -> {
            var screen = deskAt("setup", "5550100", "", false);
            Reflect.set(screen, "passwording", true);
            Reflect.<Object>call(screen, "navigate");
            return screen;
        });
        add("desk call incoming", true, () -> deskScreen(Data.desk(true, "5550100", "",
                Data.call("ringing_in", false, false, ""), CallViews.CallsRow.NONE, true)));
        add("desk call busy elsewhere", true, () -> deskScreen(Data.desk(false, "5550100", "",
                Data.call("active", true, true, ""), CallViews.CallsRow.NONE, true)));
        for (var code : codes("gui.trunkline.cell.reason.")) {
            add("desk call ended " + code, false, () -> {
                var screen = deskScreen(Data.desk(true, "5550100", "", Data.call("dialing", true, true, ""),
                        CallViews.CallsRow.NONE, true));
                Reflect.<Object>call(screen, "update", Data.desk(true, "5550100", "",
                        Data.call("ended", true, true, code), CallViews.CallsRow.NONE, true));
                return screen;
            });
        }
        noted("desk ", DESK_NOTE);
        toasts("desk", "gui.trunkline.cell.error.", "gui.trunkline.cell.toast.");
    }

    // ---- fax machine ----

    private static Screen faxScreen(dev.trunkline.mod.fax.FaxView view, String tab) {
        var menu = Reflect.<net.minecraft.world.inventory.AbstractContainerMenu>make("dev.trunkline.mod.fax.FaxMenu",
                1, mc().player.getInventory(),
                new net.minecraft.world.SimpleContainer(dev.trunkline.mod.fax.FaxBlockEntity.SIZE), Data.POS);
        Screen screen = Reflect.make("dev.trunkline.client.fax.FaxScreen", menu, mc().player.getInventory(),
                net.minecraft.network.chat.Component.translatable("block.trunkline.fax_machine"));
        mc().setScreen(screen);
        Reflect.<Object>call(screen, "update", view);
        Reflect.set(screen, "tab", tab);
        Reflect.<Object>call(screen, "rebuild");
        return screen;
    }

    private void fax() {
        for (var tab : List.of("send", "inbox", "sent", "setup")) {
            add("fax " + tab, false, () -> faxScreen(Data.fax(true, Data.NUMBER, "", "", false), tab));
            add("fax " + tab + " empty", false, () -> faxScreen(Data.fax(false, "5550100", "", "", false), tab));
        }
        add("fax reading", false, () -> faxScreen(Data.fax(true, Data.NUMBER, "", "", true), "inbox"));
        add("fax setup unnumbered", false, () -> faxScreen(Data.fax(true, "", "", "", false), "setup"));
        add("fax setup by hand", false, () -> {
            var screen = faxScreen(Data.fax(false, "", "", "", false), "setup");
            Reflect.set(screen, "advanced", true);
            Reflect.<Object>call(screen, "rebuild");
            return screen;
        });
        for (var code : codes("gui.trunkline.fax.error.")) {
            add("fax signup error " + code, false, () -> faxScreen(Data.fax(false, "", code, "", false), "setup"));
            for (var tab : List.of("send", "inbox", "setup")) {
                add("fax notice on " + tab + " " + code, false, () -> {
                    var screen = faxScreen(Data.fax(true, Data.NUMBER, "", "", false), tab);
                    Reflect.<Object>call(screen, "answer", false, "gui.trunkline.fax.error." + code);
                    return screen;
                });
            }
        }
        for (var code : codes("gui.trunkline.fax.problem.")) {
            add("fax document " + code, false, () -> faxScreen(Data.fax(true, Data.NUMBER, "", code, false), "send"));
        }
        for (var list : List.of("contacts", "blocked")) {
            for (boolean full : new boolean[] { true, false }) {
                add("fax " + list + (full ? "" : " empty"), false, () -> {
                    var screen = faxScreen(Data.fax(full, Data.NUMBER, "", "", false), "send");
                    Reflect.set(screen, "list", list);
                    Reflect.<Object>call(screen, "rebuild");
                    return screen;
                });
            }
        }
        noted("fax ", FAX_NOTE);
        add("fax page", false, () -> {
            Screen screen = Reflect.make("dev.trunkline.client.fax.FaxPageScreen", page());
            mc().setScreen(screen);
            return screen;
        });
    }

    private static Object page() {
        return new dev.trunkline.mod.fax.FaxPage(Data.ADDRESS, false, Data.AT, 1, 12, "Invoice " + Data.WORD,
                Data.TEXT + "\n\n" + Data.TEXT + "\n" + Data.WORD);
    }

    // ---- device screens ----

    private void kit(String name, Supplier<Screen> screen) {
        var first = screen.get();
        List<KitScreen.Nav> nav = Reflect.call(first, "nav");
        for (var item : nav) {
            add(name + " " + item.id(), true, () -> {
                var out = (KitScreen) screen.get();
                mc().setScreen(out);
                out.show(item.id());
                return out;
            });
        }
        add(name + " help", false, () -> {
            var out = (KitScreen) screen.get();
            mc().setScreen(out);
            out.openHelp(Reflect.call(out, "help", out.page()));
            return out;
        });
    }

    private static Screen net(String type, Object view) {
        return Reflect.make(SCREEN_PACKAGE + type, view);
    }

    private void devices() {
        for (boolean full : new boolean[] { true, false }) {
            var suffix = full ? "" : " empty";
            kit("router" + suffix, () -> net("RouterGui", Data.router(full, true)));
            kit("switch" + suffix, () -> net("SwitchGui", Data.swtch(full)));
            kit("nic" + suffix, () -> net("NicGui", Data.nic(full)));
            kit("access point" + suffix, () -> net("RadioGui", Data.radio(false, full)));
            kit("tower" + suffix, () -> net("RadioGui", Data.radio(true, full)));
            kit("backbone" + suffix, () -> net("BackboneGui", Data.backbone(full, full)));
            kit("backbone choose" + suffix, () -> net("BackboneGui", Data.backbone(false, full)));
            kit("registry" + suffix, () -> net("RegistryGui", Data.registry(full, true)));
            kit("rack" + suffix, () -> net("RackGui", Data.rack(full)));
            kit("analyzer" + suffix, () -> net("AnalyzerGui", Data.report(false, full)));
            kit("survey" + suffix, () -> net("AnalyzerGui", Data.report(true, full)));
        }
        kit("router readonly", () -> net("RouterGui", Data.router(true, false)));
        for (var key : keys("gui.trunkline.error.")) kitToast(key);
        for (var key : keys("gui.trunkline.registry.error.")) kitToast(key);
    }

    private void kitToast(String key) {
        add("router toast " + key, false, () -> {
            var screen = (KitScreen) net("RouterGui", Data.router(true, true));
            mc().setScreen(screen);
            screen.toast(said(key), false, () -> {
            });
            return screen;
        });
    }
}
