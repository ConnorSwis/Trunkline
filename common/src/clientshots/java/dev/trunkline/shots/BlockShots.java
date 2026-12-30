package dev.trunkline.shots;

import dev.trunkline.mod.ModContent;
import dev.trunkline.mod.block.DeviceBlockEntity;
import dev.trunkline.mod.block.DeviceStates;
import dev.trunkline.mod.block.NetworkBlock;
import dev.trunkline.mod.lamp.SignalLampBlockEntity;
import dev.trunkline.mod.net.NetworkService;
import java.io.File;
import java.io.IOException;
import java.lang.reflect.Field;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.decoration.ItemFrame;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Development tool, never shipped. Photographs every block, state and item in a throwaway flat world. Every scene
 * has its own plot of ground and all of them are built once, with the states set by hand (the status lights are
 * told to forget them); then only the camera moves. Last comes a small network which shows what the status lights
 * make of it by themselves. Writes to {@code -Dtrunkline.blocks}; {@code -Dtrunkline.blocks.only=a,b} builds and
 * takes those scenes only: family, states, mounted, accents, cables, close, items, polish, live, and, only
 * when named, phones, lines (long runs, bends and branches), ports (a cable into every machine) and screens.
 */
public final class BlockShots {
    private static final Logger LOG = LoggerFactory.getLogger("trunkline-blockshots");
    /** Block flags: tell clients, leave the neighbours and shapes alone. */
    private static final int QUIET = Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE;
    private static final int PLOT = 48;

    private record Step(int delay, Runnable action) {
    }

    private final ArrayDeque<Step> steps = new ArrayDeque<>();
    private final List<Consumer<ServerPlayer>> builds = new ArrayList<>();
    private File directory;
    private int waited;
    private boolean started;
    /** The corner all plots are counted from. */
    private BlockPos home;
    /** While building or photographing: the plot's number. */
    private int plot;
    private int plots;
    private String only;

    void install() {
        var target = System.getProperty("trunkline.blocks");
        if (target == null) return;
        directory = new File(target);
        directory.mkdirs();
        only = System.getProperty("trunkline.blocks.only");
        Harness.onTick(this::tick);
    }

    private void tick(Minecraft client) {
        if (!started) {
            if (!(client.screen instanceof TitleScreen) || client.getOverlay() != null) return;
            started = true;
            org.lwjgl.glfw.GLFW.glfwHideWindow(client.getWindow().getWindow());
            client.getWindow().setWindowed(1280, 720);
            createWorld(client);
            script(client);
            return;
        }
        if (client.player == null || client.level == null || client.getSingleplayerServer() == null) return;
        var step = steps.peek();
        if (step == null) return;
        if (++waited < step.delay) return;
        steps.poll();
        waited = 0;
        try {
            step.action.run();
        } catch (RuntimeException e) {
            LOG.error("Step failed", e);
        }
    }

    private void createWorld(Minecraft client) {
        client.options.pauseOnLostFocus = false;
        client.options.renderDistance().set(5);
        client.options.fov().set(55);
        client.options.guiScale().set(2);
        client.options.getSoundSourceOptionInstance(net.minecraft.sounds.SoundSource.MASTER).set(0.0);
        client.options.tutorialStep = net.minecraft.client.tutorial.TutorialSteps.NONE;
        var name = "trunkline-blocks-" + System.currentTimeMillis();
        var settings = new LevelSettings(name, GameType.CREATIVE, false, Difficulty.PEACEFUL, true, new GameRules(),
                WorldDataConfiguration.DEFAULT);
        client.createWorldOpenFlows().createFreshLevel(name, settings, new WorldOptions(1L, false, false),
                registries -> registries.registryOrThrow(Registries.WORLD_PRESET)
                        .getHolderOrThrow(WorldPresets.FLAT).value().createWorldDimensions(),
                client.screen);
    }

    // ---- steps ----

    private void then(int delay, Runnable action) {
        steps.add(new Step(delay, action));
    }

    private void server(int delay, Consumer<ServerPlayer> action) {
        then(delay, () -> {
            var client = Minecraft.getInstance();
            var server = client.getSingleplayerServer();
            var id = client.player.getUUID();
            server.submit(() -> {
                try {
                    action.accept(server.getPlayerList().getPlayer(id));
                } catch (RuntimeException e) {
                    LOG.error("Server step failed", e);
                }
            }).join();
        });
    }

    private void shot(int delay, String name) {
        then(delay, () -> {
            var client = Minecraft.getInstance();
            client.gui.getChat().clearMessages(false);
            client.getToasts().clear();
            try (var image = Screenshot.takeScreenshot(client.getMainRenderTarget())) {
                image.writeToFile(new File(directory, name + ".png"));
                LOG.info("Wrote {}", name);
            } catch (IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        });
    }

    private void command(ServerPlayer player, String command) {
        player.server.getCommands().performPrefixedCommand(player.server.createCommandSourceStack(), command);
    }

    /** The client learns the time only once a second. */
    private void time(String time) {
        server(1, player -> command(player, "time set " + time));
        then(30, () -> {
        });
    }

    private void hud(boolean shown) {
        then(1, () -> Minecraft.getInstance().options.hideGui = !shown);
    }

    /** A position on the plot which is being built or photographed. */
    private BlockPos at(int x, int y, int z) {
        return home.offset(plot * PLOT + x, y, z);
    }

    /** A new plot: what {@code build} puts there is built once, before the first picture. Returns its number. */
    private int plot(Consumer<ServerPlayer> build) {
        int number = plots++;
        builds.add(player -> {
            plot = number;
            ground(player);
            build.accept(player);
        });
        return number;
    }

    private void ground(ServerPlayer player) {
        var from = at(-14, -1, -10);
        var to = at(14, -1, 20);
        command(player, "forceload add " + from.getX() + " " + from.getZ() + " " + to.getX() + " " + to.getZ());
        for (var pos : BlockPos.betweenClosed(from, to)) {
            player.serverLevel().setBlock(pos, Blocks.LIGHT_GRAY_CONCRETE.defaultBlockState(), QUIET);
        }
    }

    /** Stands the player with the eyes at a point, looking at another, both relative to a plot. */
    private void camera(int delay, int number, double ex, double ey, double ez, double tx, double ty, double tz) {
        server(delay, player -> {
            double ox = home.getX() + number * PLOT, x = ox + ex, y = home.getY() + ey, z = home.getZ() + ez;
            double dx = ox + tx - x, dy = home.getY() + ty - y, dz = home.getZ() + tz - z;
            float yaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
            float pitch = (float) Math.toDegrees(-Math.atan2(dy, Math.sqrt(dx * dx + dz * dz)));
            player.getAbilities().flying = true;
            player.onUpdateAbilities();
            player.teleportTo(player.serverLevel(), x, y - 1.62, z, yaw, pitch);
        });
    }

    private boolean wants(String scene) {
        return only == null || List.of(only.split(",")).contains(scene);
    }

    private BlockState parse(ServerPlayer player, String state) {
        try {
            return BlockStateParser.parseForBlock(player.serverLevel().holderLookup(Registries.BLOCK),
                    "trunkline:" + state, false).blockState();
        } catch (com.mojang.brigadier.exceptions.CommandSyntaxException e) {
            throw new IllegalArgumentException(state, e);
        }
    }

    private void put(ServerPlayer player, BlockPos pos, String state) {
        var level = player.serverLevel();
        level.setBlock(pos, parse(player, state), QUIET);
        if (level.getBlockEntity(pos) instanceof DeviceBlockEntity entity) entity.setOwner(player.getUUID());
    }

    private void solid(ServerPlayer player, BlockPos pos, Block block) {
        player.serverLevel().setBlock(pos, block.defaultBlockState(), QUIET);
    }

    /** A cable which connects to whatever is around it now. */
    private void cable(ServerPlayer player, BlockPos pos, Block block) {
        var level = player.serverLevel();
        level.setBlock(pos, Block.updateFromNeighbourShapes(block.defaultBlockState(), level, pos), QUIET);
    }

    /** The status lights and the telephones leave what stands now as it was set. */
    private static void forget() {
        try {
            Field lights = NetworkService.class.getDeclaredField("lights");
            lights.setAccessible(true);
            var status = lights.get(NetworkService.current());
            Field slots = status.getClass().getDeclaredField("slots");
            slots.setAccessible(true);
            for (var slot : (List<?>) slots.get(status)) ((Map<?, ?>) slot).clear();
            // Every phone's block is shown its calls each tick, too.
            Field phones = NetworkService.class.getDeclaredField("phones");
            phones.setAccessible(true);
            var manager = phones.get(NetworkService.current());
            Field blocks = manager.getClass().getDeclaredField("blocks");
            blocks.setAccessible(true);
            ((java.util.Collection<?>) blocks.get(manager)).clear();
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    // ---- the script ----

    private void script(Minecraft client) {
        server(60, player -> {
            home = player.blockPosition().above();
            for (var rule : List.of("doDaylightCycle false", "doWeatherCycle false", "doMobSpawning false",
                    "sendCommandFeedback false", "announceAdvancements false", "randomTickSpeed 0")) {
                command(player, "gamerule " + rule);
            }
            command(player, "weather clear");
            command(player, "time set noon");
        });
        // Queued now, built in one go: the plots are laid out while the pictures are planned below.
        server(1, player -> builds.forEach(build -> build.accept(player)));
        // The chunks of the far plots finish loading only now, and their devices are looked at from then on: tell
        // the status lights to forget them all, then set the states again.
        server(100, player -> {
            forget();
            builds.forEach(build -> build.accept(player));
        });
        hud(false);
        if (wants("family")) family();
        if (wants("tower")) tower();
        if (wants("low")) lowBlocks();
        if (wants("small")) smallDevices();
        if (wants("lowrow")) lowRow();
        if (wants("cases")) cases();
        if (wants("states")) states();
        if (wants("mounted")) mounted();
        if (wants("accents")) accents();
        if (wants("cables")) cables();
        if (wants("patch")) patchRoom();
        if (wants("patch2")) patchOnMachines();
        if (only != null && wants("lines")) lines();
        if (only != null && wants("ports")) ports();
        if (only != null && wants("screens")) screens();
        if (wants("close")) closeups();
        if (wants("items")) items();
        if (wants("polish")) polish();
        if (wants("live")) live();
        if (only != null && wants("phones")) phones();
        then(10, () -> {
            LOG.info("Screenshots finished");
            client.stop();
        });
    }

    /** What stands in each family group, the first on the viewer's left. */
    private static final String[][] GROUPS = {
            { "router[facing=north,lights=idle,links=2]", "network_switch[facing=north,lights=idle,links=2]",
                    "network_interface[facing=north,lights=idle,computer=true]",
                    "server_rack[facing=north,lights=idle,load=2]" },
            { "registry_node[facing=north,lights=idle]",
                    "backbone_terminal[facing=north,lights=idle,link=up]", "cable_tap[facing=north,lights=idle]" },
            { "phone[facing=north,lights=idle]", "fax_machine[facing=north,lights=idle,paper=true]",
                    "pickup_locker[facing=north,lights=idle,s2=true,s4=true]",
                    "network_relay[facing=north,lights=idle]" },
            { "access_point[face=down,facing=north,lights=idle,clients=few]", "radio_tower[facing=north,lights=idle]",
                    "signal_lamp[face=down,pattern=steady]", "access_point[face=south,lights=idle]" } };

    /** The full-block devices: side by side, and as a wall with copper cables. */
    private static final String[] CASES = { "router[facing=north,lights=idle,links=3]",
            "network_switch[facing=north,lights=idle,links=4]",
            "network_interface[facing=north,lights=idle,computer=true]", "registry_node[facing=north,lights=idle]",
            "server_rack[facing=north,lights=idle,load=3]",
            "backbone_terminal[facing=north,lights=idle,link=up]" };

    private void cases() {
        int row = plot(player -> {
            for (int i = 0; i < CASES.length; i++) put(player, at(3 - i, 0, 0), CASES[i]);
        });
        int wall = plot(player -> {
            int[] order = { 0, 1, 2, 3, 4, 5, 6, 4, 0 };
            for (int i = 0; i < 9; i++) put(player, at(1 - i % 3, 2 - i / 3, 0), CASES[order[i]]);
            for (int y = 0; y < 4; y++) {
                for (int x : new int[] { 2, -2 }) cable(player, at(x, y, 0), ModContent.COPPER_CABLE);
            }
            for (int x = 1; x >= -1; x--) cable(player, at(x, 3, 0), ModContent.COPPER_CABLE);
        });
        for (var when : List.of("noon", "midnight")) {
            var suffix = when.equals("noon") ? "day" : "night";
            time(when);
            camera(1, row, 0.5, 2.9, -3.0, 0.5, 0.2, 0.7);
            shot(30, "cases_row_" + suffix);
            camera(1, row, 0.5, 2.9, 4.0, 0.5, 0.2, 0.3);
            shot(8, "cases_row_back_" + suffix);
            camera(1, wall, 2.6, 3.4, -3.6, 0.4, 1.3, 0.5);
            shot(30, "cases_wall_" + suffix);
        }
        time("noon");
    }

    private void family() {
        for (int g = 0; g < GROUPS.length; g++) {
            var group = GROUPS[g];
            int number = plot(player -> {
                for (int i = 0; i < group.length; i++) {
                    var pos = at(3 - 2 * i, 0, 0);
                    // The wall unit needs its wall behind it.
                    if (group[i].contains("face=south")) solid(player, pos.south(), Blocks.SMOOTH_STONE);
                    put(player, pos, group[i]);
                    if (group[i].startsWith("radio_tower")) {
                        put(player, pos.above(), "tower_mast[lights=off,top=false]");
                        put(player, pos.above(2), "tower_mast[lights=idle,top=true]");
                    }
                }
            });
            var name = "family" + (g + 1);
            boolean tower = g == 3;
            double y = tower ? 2.0 : 1.7, d = tower ? 4.4 : 3.6, ty = tower ? 1.2 : 0.35;
            time("noon");
            camera(1, number, 0.5, y, -d, 0.5, ty, 0.5);
            shot(30, name + "_front");
            camera(1, number, 3.8, 2.6, -2.4, 0.3, 0.2, 0.6);
            shot(8, name + "_angle");
            camera(1, number, 0.5, y, d + 1, 0.5, ty, 0.5);
            shot(8, name + "_back");
            time("midnight");
            camera(1, number, 0.5, y, -d, 0.5, ty, 0.5);
            shot(12, name + "_night");
        }
        time("noon");
    }

    private void grid(String name, boolean night, String[]... rows) {
        int number = plot(player -> {
            for (int r = 0; r < rows.length; r++) {
                for (int i = 0; i < rows[r].length; i++) put(player, at(4 - 2 * i, 0, 2 * r), rows[r][i]);
            }
        });
        time("noon");
        camera(1, number, 0.5, 2.9 + rows.length * 0.35, -2.6 - rows.length * 0.2, 0.5, 0, 0.2 + rows.length * 0.8);
        shot(30, name);
        if (night) {
            time("midnight");
            shot(1, name + "_night");
            // The blinking lamps at another moment of their pictures.
            shot(7, name + "_night2");
        }
    }

    private static String[] of(String format, String... values) {
        var out = new String[values.length];
        for (int i = 0; i < values.length; i++) out[i] = format.replace("#", values[i]);
        return out;
    }

    private void states() {
        var tiers = new String[] { "basic", "advanced", "enterprise", "carrier" };
        grid("tiers", true, of("router[facing=north,lights=idle,links=4,tier=#]", tiers),
                of("network_switch[facing=north,lights=idle,links=4,tier=#]", tiers));
        var links = new String[] { "0", "1", "2", "3", "4" };
        grid("links", false, of("router[facing=north,lights=idle,links=#]", links),
                of("router[facing=north,lights=idle,secured=true,links=#]", links),
                of("network_switch[facing=north,lights=idle,links=#]", links));
        var lights = new String[] { "off", "setup", "idle", "busy", "fault" };
        grid("lights", true, of("router[facing=north,links=2,lights=#]", lights),
                of("network_switch[facing=north,links=2,lights=#]", lights), of("phone[facing=north,lights=#]", lights));
        grid("facts_a", true, of("server_rack[facing=north,lights=idle,load=#]", "0", "1", "2", "3", "4"),
                of("backbone_terminal[facing=north,lights=idle,link=#]", "alone", "paired", "up"),
                new String[] { "network_interface[facing=north,lights=idle,computer=false]",
                        "network_interface[facing=north,lights=idle,computer=true]",
                        "registry_node[facing=north,lights=busy]", "cable_tap[facing=north,lights=busy]",
                        "network_relay[facing=north,lights=idle,powered=true]" });
        var clients = new String[] { "none", "few", "many" };
        grid("facts_radio", true,
                of("access_point[face=down,facing=north,lights=idle,clients=#]", clients),
                new String[] { "access_point[face=down,facing=north,lights=idle,secured=true]" },
                of("radio_tower[facing=north,lights=idle,clients=#]", clients),
                new String[] { "radio_tower[facing=north,lights=idle,secured=true]" });
        grid("facts_phone", true,
                new String[] { "phone[facing=north,lights=idle,call=idle]",
                        "phone[facing=north,lights=idle,call=ringing]", "phone[facing=north,lights=busy,call=active]",
                        "phone[facing=north,lights=idle,notice=true]" },
                of("fax_machine[facing=north,lights=idle,#]", "paper=false,tray=false", "paper=true,tray=false",
                        "paper=false,tray=true", "paper=true,tray=true"),
                of("pickup_locker[facing=north,lights=idle,#]", "s1=false", "s1=true", "s2=true,s3=true,s4=true",
                        "s1=true,s2=true,s3=true,s4=true,s5=true,s6=true"));
        time("noon");
    }

    private void lamp(ServerPlayer player, BlockPos pos, String face, int rgb, String pattern) {
        put(player, pos, "signal_lamp[face=" + face + ",pattern=" + pattern + "]");
        if (rgb >= 0 && player.serverLevel().getBlockEntity(pos) instanceof SignalLampBlockEntity lamp) {
            lamp.set(rgb, DeviceStates.Pattern.named(pattern));
        }
    }

    private void mounted() {
        // The access point: four floor turns, on a wall and under a ceiling.
        int points = plot(player -> {
            var facings = new String[] { "north", "east", "south", "west" };
            for (int i = 0; i < 4; i++) {
                put(player, at(3 - 2 * i, 0, -2), "access_point[face=down,lights=idle,facing=" + facings[i] + "]");
            }
            for (int x = -4; x <= 4; x++) {
                for (int y = 0; y <= 2; y++) solid(player, at(x, y, 2), Blocks.SMOOTH_STONE);
                solid(player, at(x, 3, 1), Blocks.SMOOTH_STONE);
            }
            put(player, at(3, 1, 1), "access_point[face=south,lights=idle]");
            put(player, at(1, 1, 1), "access_point[face=south,lights=busy,secured=true,clients=many]");
            put(player, at(-1, 2, 1), "access_point[face=up,lights=idle]");
            put(player, at(-3, 2, 1), "access_point[face=up,lights=fault]");
        });
        time("noon");
        camera(1, points, 0.5, 2.3, -5.3, 0.5, 0.8, 0);
        shot(30, "ap_mounts");
        camera(1, points, 0.5, 0.7, -2.4, 0.5, 2.0, 1.5);
        shot(8, "ap_ceiling");
        time("midnight");
        camera(1, points, 0.5, 2.3, -5.3, 0.5, 0.8, 0);
        shot(12, "ap_mounts_night");

        // Lamps on the floor, a wall and a ceiling, in several colours and patterns.
        int lamps = plot(player -> {
            int[] colours = { -1, 0xFF3B30, 0x3DDC84, 0x3B82F6, 0xFFFF55, 0xD050E0, 0xF2F2E8 };
            var patterns = new String[] { "off", "steady", "blink", "pulse", "alarm", "steady", "steady" };
            for (int x = -5; x <= 5; x++) {
                for (int y = 0; y <= 2; y++) solid(player, at(x, y, 2), Blocks.STONE_BRICKS);
                solid(player, at(x, 3, 1), Blocks.STONE_BRICKS);
            }
            for (int i = 0; i < colours.length; i++) {
                int x = 3 - i;
                lamp(player, at(x, 0, -1), "down", colours[i], patterns[i]);
                lamp(player, at(x, 1, 1), "south", colours[i], patterns[i]);
                lamp(player, at(x, 2, 1), "up", colours[i], patterns[i]);
            }
        });
        time("noon");
        camera(1, lamps, 0.5, 1.9, -4.6, 0.5, 1.0, 0.5);
        shot(30, "lamps");
        time("midnight");
        shot(12, "lamps_night");
        shot(9, "lamps_night2");
        time("noon");
    }

    private void accents() {
        var devices = new String[] { "router[facing=north,lights=idle,links=4]",
                "network_switch[facing=north,lights=idle,links=4]", "access_point[face=down,facing=north,lights=idle]",
                "network_interface[facing=north,lights=idle]", "server_rack[facing=north,lights=idle,load=4]",
                "registry_node[facing=north,lights=idle]", "backbone_terminal[facing=north,lights=idle,link=up]",
                "radio_tower[facing=north,lights=idle]",
                "phone[facing=north,lights=idle]", "fax_machine[facing=north,lights=idle]",
                "pickup_locker[facing=north,lights=idle]", "cable_tap[facing=north,lights=idle]",
                "network_relay[facing=north,lights=idle]" };
        // The default colour, then magenta, lime, white, black and orange.
        int[] dyes = { -1, 0xC74EBD, 0x80C71F, 0xF9FFFE, 0x1D1D21, 0xF9801D };
        for (int page = 0; page < 2; page++) {
            int first = page * 7;
            int number = plot(player -> {
                for (int r = 0; r < dyes.length; r++) {
                    for (int i = 0; i < 7; i++) {
                        var pos = at(6 - 2 * i, 0, 2 * r);
                        put(player, pos, devices[first + i]);
                        if (dyes[r] >= 0 && player.serverLevel().getBlockEntity(pos) instanceof DeviceBlockEntity e) {
                            e.setAccent(dyes[r]);
                        }
                    }
                }
            });
            camera(1, number, 0.5, 6.4, -3.6, 0.5, 0, 4.4);
            shot(30, "accents" + (page + 1));
        }
    }

    private static final String[] CABLED = { "router[facing=north,lights=idle,links=4]",
            "network_switch[facing=north,lights=idle,links=4]", "network_interface[facing=north,lights=idle]",
            "server_rack[facing=north,lights=idle]", "registry_node[facing=north,lights=idle]",
            "backbone_terminal[facing=north,lights=idle]", "access_point[face=down,facing=north,lights=idle]",
            "radio_tower[facing=north,lights=idle]",
            "phone[facing=north,lights=idle]", "fax_machine[facing=north,lights=idle]",
            "pickup_locker[facing=north,lights=idle]", "cable_tap[facing=north,lights=idle]",
            "network_relay[facing=north,lights=idle]", "access_point[face=south,lights=idle]" };

    private static String nameOf(String state) {
        return state.substring(0, state.indexOf('[')) + (state.contains("face=south") ? "_wall" : "")
                + (state.contains("call=active") ? "_active" : state.contains("call=ringing") ? "_ringing" : "");
    }

    /** Each device with a cable on every side which takes one, photographed from a corner and from above. */
    private void cables() {
        for (var medium : new String[] { "copper", "patch", "fiber" }) {
            var block = medium.equals("copper") ? ModContent.COPPER_CABLE
                    : medium.equals("patch") ? ModContent.PATCH_CABLE : ModContent.FIBER_CABLE;
            var states = medium.equals("fiber") ? new String[] { CABLED[0], CABLED[1], CABLED[5] } : CABLED;
            int number = plot(player -> {
                var level = player.serverLevel();
                for (int i = 0; i < states.length; i++) {
                    var state = states[i];
                    var pos = at(i % 4 * 5 - 8, 0, i / 4 * 5);
                    if (state.contains("face=south")) solid(player, pos.south(), Blocks.SMOOTH_STONE);
                    put(player, pos, state);
                    var device = level.getBlockState(pos);
                    for (var side : Direction.values()) {
                        if (side == Direction.DOWN) continue;
                        if (state.contains("face=south") && side == Direction.SOUTH) continue;
                        if (((NetworkBlock) device.getBlock()).takesCable(device, side)) {
                            cable(player, pos.relative(side), block);
                        }
                    }
                }
            });
            for (int i = 0; i < states.length; i++) {
                int x = i % 4 * 5 - 8, z = i / 4 * 5;
                var name = "cable_" + medium + "_" + nameOf(states[i]);
                camera(1, number, x + 2.0, 2.1, z - 1.4, x + 0.5, 0.35, z + 0.5);
                shot(i == 0 ? 30 : 8, name);
                camera(1, number, x + 0.5, 3.0, z - 0.3, x + 0.5, 0.3, z + 0.55);
                shot(6, name + "_top");
            }
        }
    }

    private void wire(ServerPlayer player, int x, int y, int z, String sides, String colour) {
        put(player, at(x, y, z), "patch_cable[face=" + sides + ",colour=" + colour + "]");
    }

    /**
     * Patch cable as it is laid: a run from the floor up a wall and along the ceiling, round outer edges of a plinth
     * and of a column, junctions, colours, and wires into machines.
     */
    private void patchRoom() {
        int room = plot(player -> {
            for (int x = -6; x <= 6; x++) {
                for (int y = 0; y <= 3; y++) solid(player, at(x, y, 3), Blocks.WHITE_CONCRETE);
            }
            for (int x = -1; x <= 6; x++) {
                for (int z = 0; z <= 2; z++) solid(player, at(x, 4, z), Blocks.SMOOTH_STONE);
            }
            // From an interface over floor, back wall and ceiling to a router on a shelf.
            put(player, at(4, 0, -2), "network_interface[facing=north,lights=idle]");
            for (int z = -1; z <= 1; z++) wire(player, 4, 0, z, "down", "red");
            wire(player, 4, 0, 2, "down_south", "red");
            wire(player, 4, 1, 2, "south", "red");
            wire(player, 4, 2, 2, "south", "red");
            wire(player, 4, 3, 2, "up_south", "red");
            wire(player, 4, 3, 1, "up", "red");
            wire(player, 4, 3, 0, "up", "red");
            wire(player, 3, 3, 0, "up", "red");
            wire(player, 2, 3, 0, "up", "red");
            put(player, at(1, 3, 0), "network_switch[facing=north,lights=idle,links=1]");
            // Over a plinth: up its side, across the top and down again.
            solid(player, at(0, 0, 0), Blocks.SPRUCE_PLANKS);
            wire(player, 2, 0, 0, "down", "none");
            wire(player, 1, 0, 0, "down_west", "none");
            wire(player, 0, 1, 0, "down", "none");
            wire(player, -1, 0, 0, "down_east", "none");
            wire(player, -2, 0, 0, "down", "none");
            put(player, at(3, 0, 0), "network_interface[facing=west,lights=idle]");
            put(player, at(-3, 0, 0), "network_switch[facing=north,lights=idle,links=1]");
            // Along the wall and round a column which stands out of it.
            solid(player, at(-3, 1, 2), Blocks.QUARTZ_PILLAR);
            solid(player, at(-3, 2, 2), Blocks.QUARTZ_PILLAR);
            solid(player, at(-3, 3, 2), Blocks.QUARTZ_PILLAR);
            for (int x = 1; x >= -1; x--) wire(player, x, 2, 2, "south", "blue");
            wire(player, -2, 2, 2, "south_west", "blue");
            wire(player, -3, 2, 1, "south", "blue");
            wire(player, -4, 2, 2, "south_east", "blue");
            wire(player, -5, 2, 2, "south", "blue");
            wire(player, 2, 2, 2, "south", "blue");
            put(player, at(-6, 2, 2), "network_switch[facing=north,lights=idle,links=1]");
            // Junctions on the floor, three wires of other colours beside each other.
            for (int x = -5; x <= 0; x++) wire(player, x, 0, -3, "down", "lime");
            for (int z = -5; z <= -1; z++) wire(player, -3, 0, z, "down", "lime");
            wire(player, -3, 0, -3, "down", "lime");
            wire(player, -1, 0, -4, "down", "lime");
            wire(player, -1, 0, -5, "down", "lime");
            for (int z = -5; z <= -2; z++) {
                wire(player, 1, 0, z, "down", "yellow");
                wire(player, 2, 0, z, "down", "magenta");
                wire(player, 3, 0, z, "down", "cyan");
            }
        });
        int machines = plot(player -> {
            var states = new String[] { "router[facing=north,lights=idle,links=3]",
                    "server_rack[facing=north,lights=idle]", "phone[facing=north,lights=idle]",
                    "access_point[face=down,facing=north,lights=idle]", "fax_machine[facing=north,lights=idle]" };
            for (int i = 0; i < states.length; i++) {
                int x = 8 - i * 4;
                put(player, at(x, 0, 0), states[i]);
                for (var side : new Direction[] { Direction.EAST, Direction.WEST, Direction.SOUTH }) {
                    var from = at(x, 0, 0).relative(side);
                    put(player, from, "patch_cable[face=down,colour=" + (i % 2 == 0 ? "none" : "orange") + "]");
                }
            }
            // Thick copper with a patch cable entering it, and a wire going up over an edge into a router.
            for (int x = 8; x >= 6; x--) cable(player, at(x, 0, 4), ModContent.COPPER_CABLE);
            for (int x = 5; x >= 3; x--) wire(player, x, 0, 4, "down", "none");
            solid(player, at(-1, 0, 4), Blocks.SMOOTH_STONE);
            put(player, at(-1, 1, 4), "router[facing=north,lights=idle,links=1]");
            wire(player, 0, 0, 4, "down_west", "red");
            wire(player, 1, 0, 4, "down", "red");
            wire(player, 2, 0, 4, "down", "red");
        });
        time("noon");
        camera(1, room, 0.5, 3.0, -7.5, 0.0, 1.3, 1.0);
        shot(40, "patch_room");
        camera(1, room, 6.3, 2.6, -2.4, 3.6, 1.8, 2.0);
        shot(12, "patch_floor_wall_ceiling");
        camera(1, room, 2.4, 1.9, -2.2, 0.3, 0.4, 0.6);
        shot(12, "patch_plinth_outer_corners");
        camera(1, room, -0.6, 2.8, -1.3, -3.0, 2.3, 2.0);
        shot(12, "patch_column_outer_corners");
        camera(1, room, -1.4, 3.3, -6.2, -2.0, 0.0, -3.0);
        shot(12, "patch_junctions");
        camera(1, room, 4.6, 2.6, -6.6, 2.0, 0.0, -3.2);
        shot(12, "patch_colours");
        camera(1, room, 2.3, 1.7, 0.2, 4.2, 3.5, 2.2);
        shot(12, "patch_ceiling");
        camera(1, machines, 0.5, 4.2, -5.2, 0.5, 0.0, 0.6);
        shot(30, "patch_machines");
        camera(1, machines, 9.9, 2.0, -1.8, 8.3, 0.2, 0.4);
        shot(12, "patch_into_router");
        camera(1, machines, 1.8, 1.8, -1.9, 0.3, 0.1, 0.4);
        shot(12, "patch_into_phone");
        camera(1, machines, 7.0, 1.9, 2.0, 5.6, 0.2, 4.6);
        shot(12, "patch_into_copper");
        camera(1, machines, 2.4, 2.4, 1.6, -0.2, 0.9, 4.5);
        shot(12, "patch_over_edge");
    }

    /**
     * Patch cable lying on a router and an interface (top, side and front) and plugged into them, and on a wall
     * beside machines whose panels lie back from their faces.
     */
    private void patchOnMachines() {
        int on = plot(player -> {
            for (int x = -5; x <= 5; x++) {
                for (int y = 0; y <= 2; y++) solid(player, at(x, y, 1), Blocks.WHITE_CONCRETE);
            }
            var states = new String[] { "router[facing=north,lights=idle,links=3]",
                    "network_interface[facing=north,lights=idle]" };
            for (int i = 0; i < 2; i++) {
                int x = 2 - 4 * i;
                var colour = i == 0 ? "red" : "lime";
                put(player, at(x, 0, 0), states[i]);
                wire(player, x, 1, 0, "down_south", colour);
                wire(player, x, 2, 0, "south", colour);
                wire(player, x + 1, 0, 0, "down_west", colour);
                wire(player, x, 0, -1, "down_south", colour);
                wire(player, x, 0, -2, "down", colour);
                wire(player, x, 0, -3, "down", colour);
            }
        });
        int beside = plot(player -> {
            for (int x = -6; x <= 6; x++) {
                for (int y = 0; y <= 3; y++) solid(player, at(x, y, 1), Blocks.WHITE_CONCRETE);
            }
            var states = new String[] { "network_interface[facing=north,lights=idle]",
                    "backbone_terminal[facing=north,lights=idle]" };
            for (int i = 0; i < 2; i++) {
                int x = 2 - 4 * i;
                put(player, at(x, 1, 0), states[i]);
                wire(player, x + 1, 1, 0, "south", "orange");
                wire(player, x - 1, 1, 0, "south", "orange");
                wire(player, x, 2, 0, "south", "orange");
            }
        });
        time("noon");
        camera(1, on, 0.5, 3.4, -4.6, 0.5, 0.6, 0.0);
        shot(40, "v2_on_machines");
        camera(1, on, 4.6, 2.4, -2.3, 2.5, 0.7, 0.0);
        shot(12, "v2_on_router");
        camera(1, on, -4.2, 2.4, -2.3, -1.5, 0.7, 0.0);
        shot(12, "v2_on_interface");
        camera(1, beside, 0.5, 2.6, -4.6, 0.5, 1.4, 1.0);
        shot(30, "v2_wall_beside_inset");
        camera(1, beside, 3.9, 2.7, -1.6, 2.4, 1.4, 0.8);
        shot(12, "v2_wall_beside_interface");
    }

    /** Thick cable laid through these places of a plot, all set first and then joined. */
    private void lay(ServerPlayer player, String state, List<BlockPos> places) {
        var level = player.serverLevel();
        var block = parse(player, state);
        for (var pos : places) level.setBlock(pos, block, QUIET);
        for (var pos : places) level.setBlock(pos, Block.updateFromNeighbourShapes(block, level, pos), QUIET);
    }

    private static final String[] LINES = { "copper_cable", "copper_cable[colour=red]",
            "copper_cable[colour=light_blue]", "fiber_cable", "fiber_cable[colour=yellow]" };

    /** Long straight runs along each axis, and bends, branches and loose ends. */
    private void lines() {
        time("noon");
        for (var along : new Direction.Axis[] { Direction.Axis.X, Direction.Axis.Z }) {
            int number = plot(player -> {
                for (int i = 0; i < LINES.length; i++) {
                    var places = new ArrayList<BlockPos>();
                    for (int d = -3; d <= 3; d++) {
                        places.add(along == Direction.Axis.X ? at(d, 0, 2 * i) : at(2 * i - 4, 0, d + 3));
                    }
                    lay(player, LINES[i], places);
                }
            });
            var name = "line_" + along.getName();
            if (along == Direction.Axis.X) {
                camera(1, number, 0.5, 6.0, -1.0, 0.5, 0, 3.8);
                shot(30, name + "_above");
                camera(1, number, 1.0, 1.3, -2.6, 0.6, 0.3, 1.0);
                shot(8, name + "_side");
                camera(1, number, -0.5, 1.9, 11.0, 0.2, 0.3, 7.0);
                shot(8, name + "_back");
                camera(1, number, 0.5, 2.4, -0.9, 0.5, 0.4, 0.6);
                shot(8, name + "_near");
            } else {
                camera(1, number, 0.5, 7.0, -2.0, 0.5, 0, 3.6);
                shot(30, name + "_above");
                camera(1, number, -7.0, 2.2, 3.5, -2.0, 0.3, 3.5);
                shot(8, name + "_side");
                camera(1, number, 8.0, 2.2, 2.5, 3.0, 0.3, 3.5);
                shot(8, name + "_side2");
                camera(1, number, -2.2, 2.0, 0.8, -3.4, 0.4, 2.0);
                shot(8, name + "_near");
            }
        }
        int columns = plot(player -> {
            for (int i = 0; i < LINES.length; i++) {
                var places = new ArrayList<BlockPos>();
                for (int y = 0; y < 5; y++) places.add(at(4 - 2 * i, y, 0));
                lay(player, LINES[i], places);
            }
        });
        camera(1, columns, 0.5, 2.6, -6.5, 0.5, 2.4, 0.5);
        shot(30, "line_y_front");
        camera(1, columns, 6.8, 3.2, 4.0, 1.5, 2.2, 0.5);
        shot(8, "line_y_back");
        camera(1, columns, 2.0, 2.4, -1.6, 2.5, 1.6, 0.5);
        shot(8, "line_y_near");
        for (var medium : new String[] { "copper_cable", "fiber_cable", "copper_cable[colour=lime]" }) {
            int number = plot(player -> {
                var places = new ArrayList<BlockPos>();
                // A cross, a corner, a T, a loose end and a lone piece; then a tree going up.
                for (int d = -2; d <= 2; d++) {
                    places.add(at(3 + d, 0, 2));
                    if (d != 0) places.add(at(3, 0, 2 + d));
                }
                for (int d = 0; d <= 2; d++) places.add(at(-4 + d, 0, 0));
                for (int d = 1; d <= 2; d++) places.add(at(-4, 0, d));
                for (int d = -4; d <= -2; d++) places.add(at(d, 0, 5));
                places.add(at(-3, 0, 6));
                places.add(at(0, 0, -1));
                places.add(at(-1, 0, 7));
                places.add(at(0, 0, 7));
                for (int y = 0; y <= 2; y++) places.add(at(2, y, 6));
                places.add(at(3, 2, 6));
                places.add(at(4, 2, 6));
                places.add(at(4, 1, 6));
                places.add(at(4, 0, 6));
                places.add(at(2, 2, 7));
                places.add(at(2, 3, 6));
                lay(player, medium, places);
            });
            var name = "bends_" + medium.replaceAll("\\[colour=(\\w+)\\]", "_$1");
            camera(1, number, 0.5, 8.0, -2.5, 0.5, 0, 3.5);
            shot(30, name + "_above");
            camera(1, number, -5.6, 2.6, -2.2, -2.8, 0.3, 1.6);
            shot(8, name + "_corner");
            camera(1, number, 6.2, 2.8, -1.4, 3.2, 0.3, 2.4);
            shot(8, name + "_cross");
            camera(1, number, 0.0, 3.6, 2.4, 3.2, 1.2, 6.6);
            shot(8, name + "_tree");
        }
    }

    /**
     * Each machine with a cable to every side which takes one: from above at two corners, and from underneath with a
     * cable coming up into it.
     */
    private void ports() {
        var machines = new String[] { "router[facing=north,lights=idle]", "network_switch[facing=north,lights=idle]",
                "network_interface[facing=north,lights=idle]", "registry_node[facing=north,lights=idle]",
                "backbone_terminal[facing=north,lights=idle]", "radio_tower[facing=north,lights=idle]",
                "pickup_locker[facing=north]", "cable_tap[facing=north,lights=idle]",
                "network_relay[facing=north,lights=idle]", "access_point[face=down,facing=north,lights=idle]",
                "access_point[face=south,lights=idle]", "access_point[face=up,lights=idle]",
                "phone[facing=north,lights=idle]", "phone[facing=north,wall=true,lights=idle]",
                "fax_machine[facing=north,lights=idle]" };
        time("noon");
        for (var state : machines) {
            var name = state.substring(0, state.indexOf('['))
                    + (state.contains("face=south") || state.contains("wall=true") ? "_wall"
                            : state.contains("face=up") ? "_ceiling" : "");
            boolean wall = name.endsWith("_wall"), ceiling = name.endsWith("_ceiling");
            for (var medium : new String[] { "copper", "fiber" }) {
                if (medium.equals("fiber") && !List.of("router", "network_interface", "phone", "access_point_wall")
                        .contains(name)) continue;
                int number = plot(player -> {
                    var base = at(0, 1, 0);
                    if (wall) solid(player, base.south(), Blocks.SMOOTH_STONE);
                    if (ceiling) solid(player, base.above(), Blocks.GLASS);
                    put(player, base, state);
                    var device = player.serverLevel().getBlockState(base);
                    for (var side : Direction.values()) {
                        if (wall && side == Direction.SOUTH || ceiling && side == Direction.UP
                                || !((NetworkBlock) device.getBlock()).takesCable(device, side)) continue;
                        var places = new ArrayList<BlockPos>();
                        for (int far = 1; far <= (side == Direction.DOWN ? 1 : 2); far++) {
                            places.add(base.relative(side, far));
                        }
                        // The side cables rest on a slab of stone, so that only the machine's own shows below.
                        if (side.getAxis().isHorizontal()) {
                            for (var pos : places) solid(player, pos.below(), Blocks.SMOOTH_STONE);
                        }
                        lay(player, medium + "_cable", places);
                    }
                    if (!wall) solid(player, base.below(2), Blocks.SMOOTH_STONE);
                });
                var label = "port_" + name + "_" + medium;
                camera(1, number, -0.9, 2.9, -1.0, 0.5, 1.3, 0.5);
                shot(30, label + "_a");
                camera(1, number, 1.9, 2.9, wall ? -1.0 : 1.9, 0.5, 1.3, 0.5);
                shot(8, label + "_b");
                camera(1, number, 0.5, 3.6, -0.3, 0.5, 1.0, 0.55);
                shot(6, label + "_top");
            }
            // With nothing but one cable, on the floor, from the side and from in front.
            for (var side : new Direction[] { Direction.WEST, Direction.EAST, Direction.NORTH, Direction.SOUTH,
                    Direction.UP }) {
                if (wall && side == Direction.SOUTH || ceiling && side == Direction.UP
                        || !List.of("phone", "phone_wall", "access_point", "access_point_wall", "fax_machine",
                                "network_interface").contains(name)) continue;
                int number = plot(player -> {
                    var base = at(0, 0, 0);
                    if (wall) solid(player, base.south(), Blocks.SMOOTH_STONE);
                    put(player, base, state);
                    var places = new ArrayList<BlockPos>();
                    for (int far = 1; far <= (side == Direction.UP ? 1 : 3); far++) {
                        places.add(base.relative(side, far));
                    }
                    lay(player, "copper_cable", places);
                });
                var label = "one_" + name + "_" + side.getName();
                double x = side.getStepX(), z = side.getStepZ();
                if (side == Direction.UP) camera(1, number, -0.8, 1.6, -0.9, 0.5, 0.6, 0.5);
                else camera(1, number, 0.5 + 1.1 * x + 1.4 * z, 1.25, 0.5 + 1.1 * z - 1.4 * x, 0.5 + 0.3 * x, 0.25,
                        0.5 + 0.3 * z);
                shot(20, label);
                if (side.getAxis().isHorizontal()) {
                    camera(1, number, 0.5 + 1.1 * x - 1.4 * z, 1.25, 0.5 + 1.1 * z + 1.4 * x, 0.5 + 0.3 * x, 0.25,
                            0.5 + 0.3 * z);
                    shot(6, label + "_2");
                }
            }
        }
    }

    /** The telephones' displays straight on, in each call state, on the desk and on the wall. */
    private void screens() {
        time("noon");
        var calls = new String[] { "idle", "ringing", "active" };
        int number = plot(player -> {
            for (int i = 0; i < calls.length; i++) {
                put(player, at(3 - 3 * i, 0, 0), "phone[facing=north,lights=idle,call=" + calls[i] + "]");
                solid(player, at(3 - 3 * i, 1, 4), Blocks.SMOOTH_STONE);
                put(player, at(3 - 3 * i, 1, 3), "phone[facing=north,wall=true,lights=idle,call=" + calls[i] + "]");
            }
        });
        for (int i = 0; i < calls.length; i++) {
            int x = 3 - 3 * i;
            camera(1, number, x + 0.62, 1.15, -0.25, x + 0.62, 0.2, 0.55);
            shot(i == 0 ? 30 : 8, "screen_desk_" + calls[i]);
            shot(5, "screen_desk_" + calls[i] + "_2");
            camera(1, number, x + 0.62, 1.8, 2.5, x + 0.62, 1.8, 3.8);
            shot(8, "screen_wall_" + calls[i]);
        }
    }

    /** One block each, within reach, with its outline and crosshair. */
    private void closeups() {
        var all = new ArrayList<String>();
        for (var group : GROUPS) all.addAll(List.of(group));
        all.add("phone[facing=north,lights=busy,call=active]");
        all.add("phone[facing=north,lights=idle,call=ringing,notice=true]");
        all.add("tower_mast[lights=idle,top=true]");
        all.add("signal_lamp[face=south,pattern=steady]");
        int number = plot(player -> {
            for (int i = 0; i < all.size(); i++) {
                var pos = at(i % 5 * 4 - 8, 0, i / 5 * 4);
                if (all.get(i).contains("face=south")) solid(player, pos.south(), Blocks.SMOOTH_STONE);
                put(player, pos, all.get(i));
            }
        });
        time("noon");
        hud(true);
        for (int i = 0; i < all.size(); i++) {
            int x = i % 5 * 4 - 8, z = i / 5 * 4;
            var name = nameOf(all.get(i));
            boolean wall = all.get(i).contains("face=south");
            double ty = name.startsWith("signal") ? 0.3 : name.startsWith("tower_mast") ? 0.6
                    : name.startsWith("phone") || name.startsWith("fax") || name.startsWith("access") ? 0.2 : 0.4;
            camera(1, number, x + (wall ? 1.4 : 1.55), wall ? 1.0 : 1.35, z - 0.55, x + 0.5, wall ? 0.5 : ty,
                    z + (wall ? 0.8 : 0.5));
            shot(i == 0 ? 30 : 8, "close_" + name);
        }
        hud(false);
    }

    private static List<ItemStack> allItems() {
        var out = new ArrayList<ItemStack>();
        for (var block : ModContent.blocks()) out.add(new ItemStack(block));
        for (var item : ModContent.items()) out.add(new ItemStack(item));
        out.add(new ItemStack(ModContent.FAX_PAGE));
        return out;
    }

    private void guiScale(int scale) {
        then(2, () -> {
            var client = Minecraft.getInstance();
            client.options.guiScale().set(scale);
            client.resizeDisplay();
        });
    }

    /** A radio tower as it grows: the cabinet with cables on every side and below, then one and four masts. */
    private void tower() {
        time("noon");
        int alone = towerPlot(0, 1);
        camera(1, alone, -2.6, 3.4, -2.8, 0.5, 1.4, 0.5);
        shot(40, "tower_alone");
        camera(1, alone, 3.8, 3.4, 3.2, 0.5, 1.4, 0.5);
        shot(10, "tower_alone_back");
        int bare = plot(player -> put(player, at(0, 0, 0), "radio_tower[facing=north,lights=idle]"));
        camera(1, bare, -1.0, 2.0, -1.5, 0.5, 0.5, 0.5);
        shot(30, "tower_bare");
        int one = towerPlot(1, 0);
        camera(1, one, -2.8, 3.2, -3.2, 0.5, 1.2, 0.5);
        shot(30, "tower_one");
        int four = towerPlot(4, 0);
        camera(1, four, -4.6, 4.6, -5.6, 0.5, 2.6, 0.5);
        shot(30, "tower_four");
        // As a player sees it, standing on the ground a few steps away.
        camera(1, four, -4.4, 1.62, -6.2, 0.5, 2.3, 0.5);
        shot(10, "tower_eye");
        time("midnight");
        shot(12, "tower_four_night");
        time("noon");
        int close = closePlot();
        camera(1, close, -1.0, 1.9, -1.6, 0.5, 0.65, 0.5);
        shot(30, "tower_close_front");
        camera(1, close, 2.4, 2.1, 2.2, 0.5, 0.55, 0.5);
        shot(10, "tower_close_back");
    }

    /** The cabinet with its door free: copper to the west, fibre to the east, patch cable behind. */
    private int closePlot() {
        return plot(player -> {
            var base = at(0, 0, 0);
            put(player, base, "radio_tower[facing=north,lights=idle]");
            cables(player, base, new Object[][] { { Direction.WEST, ModContent.COPPER_CABLE },
                    { Direction.EAST, ModContent.FIBER_CABLE }, { Direction.SOUTH, ModContent.PATCH_CABLE } }, false);
        });
    }

    private void cables(ServerPlayer player, BlockPos base, Object[][] sides, boolean raised) {
        for (var side : sides) {
            var direction = (Direction) side[0];
            var block = (Block) side[1];
            for (int far = 1; far <= 2; far++) {
                var pos = base.relative(direction, far);
                if (raised) solid(player, pos.below(), Blocks.SMOOTH_STONE);
                player.serverLevel().setBlock(pos, block.defaultBlockState(), QUIET);
            }
            for (int far = 1; far <= 2; far++) cable(player, base.relative(direction, far), block);
        }
    }

    /**
     * A tower with that many masts, its cabinet {@code raise} blocks up (so that a cable comes from below): copper
     * to the east and west, fibre to the front, patch cable behind.
     */
    private int towerPlot(int masts, int raise) {
        return plot(player -> {
            var base = at(0, raise, 0);
            for (int i = masts; i >= 1; i--) {
                put(player, base.above(i), "tower_mast[lights=idle,top=" + (i == masts) + "]");
            }
            put(player, base, "radio_tower[facing=north,lights=idle]");
            var sides = new Object[][] { { Direction.EAST, ModContent.COPPER_CABLE },
                    { Direction.WEST, ModContent.FIBER_CABLE }, { Direction.NORTH, ModContent.COPPER_CABLE },
                    { Direction.SOUTH, ModContent.PATCH_CABLE } };
            cables(player, base, sides, raise > 0);
            if (raise > 0) {
                player.serverLevel().setBlock(base.below(), ModContent.COPPER_CABLE.defaultBlockState(), QUIET);
                cable(player, base.below(), ModContent.COPPER_CABLE);
            }
        });
    }

    /** The devices which do not fill their block, with a cable of each kind coming to every side. */
    private void lowBlocks() {
        var states = new String[] { "access_point[face=down,facing=north,lights=idle]",
                "fax_machine[facing=north,lights=idle]", "phone[facing=north,lights=idle]" };
        var blocks = new Block[] { ModContent.COPPER_CABLE, ModContent.PATCH_CABLE, ModContent.FIBER_CABLE };
        time("noon");
        for (int i = 0; i < states.length; i++) {
            var state = states[i];
            var name = state.substring(0, state.indexOf('['));
            for (var block : blocks) {
                int number = plot(player -> {
                    put(player, at(0, 0, 0), state);
                    for (var side : Direction.Plane.HORIZONTAL) {
                        player.serverLevel().setBlock(at(0, 0, 0).relative(side), block.defaultBlockState(), QUIET);
                        cable(player, at(0, 0, 0).relative(side), block);
                    }
                });
                var cable = BuiltInRegistries.BLOCK.getKey(block).getPath();
                camera(1, number, -1.3, 1.6, -1.3, 0.5, 0.2, 0.5);
                shot(30, "low_" + name + "_" + cable);
                camera(1, number, 2.3, 1.6, 2.3, 0.5, 0.2, 0.5);
                shot(8, "low_" + name + "_" + cable + "_back");
            }
        }
    }

    /** The cable tap, the network relay and the signal lamp in each of their states, cabled, by day and night. */
    private void smallDevices() {
        var states = new String[] { "off", "setup", "idle", "busy", "fault" };
        int taps = plot(player -> {
            for (int i = 0; i < states.length; i++) {
                put(player, at(4 - 2 * i, 0, 0), "cable_tap[facing=north,lights=" + states[i] + "]");
            }
            for (int x = 5; x >= -5; x -= 2) cable(player, at(x, 0, 0), ModContent.COPPER_CABLE);
        });
        var relayStates = new String[] { "lights=off", "lights=idle", "lights=busy,powered=true",
                "lights=fault,powered=true" };
        int relays = plot(player -> {
            for (int i = 0; i < relayStates.length; i++) {
                put(player, at(3 - 2 * i, 0, 0), "network_relay[facing=north," + relayStates[i] + "]");
            }
            for (int x = 4; x >= -4; x -= 2) cable(player, at(x, 0, 0), ModContent.COPPER_CABLE);
        });
        int lamps = plot(player -> {
            var patterns = new String[] { "off", "steady", "blink", "pulse", "alarm" };
            int[] colours = { -1, 0xFF3020, 0xFFB020, 0x3070FF, 0x30E060 };
            for (int x = -5; x <= 5; x++) {
                for (int y = 0; y <= 2; y++) solid(player, at(x, y, 2), Blocks.SMOOTH_STONE);
            }
            for (int i = 0; i < patterns.length; i++) {
                lamp(player, at(4 - 2 * i, 0, 0), "down", colours[i], patterns[i]);
                lamp(player, at(4 - 2 * i, 1, 1), "south", colours[i], patterns[i]);
            }
        });
        for (var when : List.of("noon", "midnight")) {
            var suffix = when.equals("noon") ? "day" : "night";
            time(when);
            camera(1, taps, 0.5, 3.0, -4.6, 0.5, 0.2, 0.7);
            shot(30, "small_tap_" + suffix);
            camera(1, relays, 0.5, 2.8, -4.0, 0.5, 0.2, 0.7);
            shot(30, "small_relay_" + suffix);
            camera(1, lamps, 0.5, 3.0, -4.4, 0.5, 0.6, 1.0);
            shot(30, "small_lamp_" + suffix);
        }
        time("noon");
        camera(1, taps, -0.6, 1.9, -1.5, 0.5, 0.6, 0.5);
        shot(30, "small_tap_close");
        camera(1, relays, 2.6, 1.9, -1.5, 1.5, 0.55, 0.5);
        shot(10, "small_relay_close");
        camera(1, lamps, 3.0, 1.7, -1.8, 2.2, 0.6, 0.8);
        shot(10, "small_lamp_close");
    }

    /** The three low devices beside each other, a cable coming to each from both sides and from behind. */
    private void lowRow() {
        var devices = new String[] { "access_point[face=down,facing=north,lights=idle]",
                "fax_machine[facing=north,lights=idle]", "phone[facing=north,lights=idle]" };
        var cables = new Block[] { ModContent.PATCH_CABLE, ModContent.FIBER_CABLE, ModContent.COPPER_CABLE };
        int number = plot(player -> {
            for (int i = 0; i < devices.length; i++) {
                var pos = at(3 - 3 * i, 0, 0);
                put(player, pos, devices[i]);
                for (var side : new Direction[] { Direction.EAST, Direction.WEST, Direction.SOUTH }) {
                    player.serverLevel().setBlock(pos.relative(side), cables[i].defaultBlockState(), QUIET);
                    cable(player, pos.relative(side), cables[i]);
                }
            }
        });
        time("noon");
        camera(1, number, 0.5, 2.6, -3.6, 0.5, 0.1, 0.6);
        shot(30, "lowrow");
        camera(1, number, -0.4, 1.9, -1.9, -2.4, 0.2, 0.6);
        shot(10, "lowrow_close");
    }

    private void items() {
        // Item frames on a wall.
        int number = plot(player -> {
            var level = player.serverLevel();
            for (int x = -6; x <= 6; x++) {
                for (int y = 0; y <= 4; y++) solid(player, at(x, y, 1), Blocks.SPRUCE_PLANKS);
            }
            level.getEntitiesOfClass(ItemFrame.class, new net.minecraft.world.phys.AABB(at(0, 2, 0)).inflate(8))
                    .forEach(net.minecraft.world.entity.Entity::discard);
            var items = allItems();
            for (int i = 0; i < items.size(); i++) {
                var frame = new ItemFrame(level, at(4 - i % 9, 3 - i / 9, 0), Direction.NORTH);
                frame.setItem(items.get(i), false);
                level.addFreshEntity(frame);
            }
        });
        time("noon");
        camera(1, number, 0.5, 2.4, -4.6, 0.5, 2.4, 1);
        shot(40, "items_frames");
        camera(1, number, 2.2, 2.6, -1.6, 2.5, 2.4, 1);
        shot(8, "items_frames_close");

        server(2, player -> {
            player.getInventory().clearContent();
            var items = allItems();
            for (int i = 0; i < items.size() && i < 36; i++) player.getInventory().setItem(i, items.get(i));
            player.setGameMode(GameType.SURVIVAL);
        });
        hud(true);
        then(10, () -> {
            var client = Minecraft.getInstance();
            client.setScreen(new InventoryScreen(client.player));
        });
        shot(20, "items_inventory");
        guiScale(5);
        shot(10, "items_inventory_big");
        guiScale(2);
        then(2, () -> Minecraft.getInstance().setScreen(null));
        server(5, player -> player.setGameMode(GameType.CREATIVE));
        for (var item : List.of(ModContent.HANDSET, ModContent.CELLPHONE, ModContent.ROUTER.asItem())) {
            var name = BuiltInRegistries.ITEM.getKey(item).getPath();
            server(2, player -> {
                player.getInventory().clearContent();
                player.getInventory().setItem(player.getInventory().selected, new ItemStack(item));
            });
            camera(1, number, -10, 1.6, -6, -10, 1.4, 0);
            hud(true);
            shot(20, "hand_first_" + name);
            hud(false);
            then(1, () -> Minecraft.getInstance().options.setCameraType(CameraType.THIRD_PERSON_FRONT));
            shot(10, "hand_third_" + name);
            then(1, () -> Minecraft.getInstance().options.setCameraType(CameraType.FIRST_PERSON));
        }
        server(2, player -> {
            player.getInventory().clearContent();
            player.getInventory().offhand.set(0, new ItemStack(ModContent.CELLPHONE));
        });
        hud(true);
        shot(20, "hand_left_first_cellphone");
        hud(false);
        then(1, () -> Minecraft.getInstance().options.setCameraType(CameraType.THIRD_PERSON_FRONT));
        shot(10, "hand_left_third_cellphone");
        then(1, () -> Minecraft.getInstance().options.setCameraType(CameraType.FIRST_PERSON));
        server(2, player -> player.getInventory().clearContent());
    }

    /** The telephones alone: the cellphone in every place an item is seen, and the desk phone. */
    private void phones() {
        int desk = plot(player -> {
            var states = new String[] { "call=idle", "call=ringing,notice=true", "call=active" };
            for (int i = 0; i < states.length; i++) {
                put(player, at(2 - 2 * i, 0, 0), "phone[facing=north,wall=false,lights=idle," + states[i] + "]");
                cable(player, at(2 - 2 * i, 0, 1), ModContent.COPPER_CABLE);
                cable(player, at(2 - 2 * i, 0, 2), ModContent.COPPER_CABLE);
            }
        });
        int wall = plot(player -> {
            for (int x = -4; x <= 4; x++) {
                for (int y = 0; y <= 2; y++) solid(player, at(x, y, 1), Blocks.SMOOTH_STONE);
            }
            var states = new String[] { "call=idle", "call=ringing,notice=true", "call=active" };
            for (int i = 0; i < states.length; i++) {
                put(player, at(2 - 2 * i, 1, 0), "phone[facing=north,wall=true,lights=idle," + states[i] + "]");
            }
        });
        int hand = plot(player -> {
            var level = player.serverLevel();
            for (int y = 0; y <= 3; y++) {
                for (int x = 3; x <= 6; x++) solid(player, at(x, y, 4), Blocks.SPRUCE_PLANKS);
            }
            level.getEntitiesOfClass(net.minecraft.world.entity.Entity.class,
                    new net.minecraft.world.phys.AABB(at(0, 1, 0)).inflate(12),
                    e -> !(e instanceof net.minecraft.world.entity.player.Player))
                    .forEach(net.minecraft.world.entity.Entity::discard);
            var frame = new ItemFrame(level, at(4, 1, 3), Direction.NORTH);
            frame.setItem(new ItemStack(ModContent.CELLPHONE), false);
            level.addFreshEntity(frame);
            var stand = at(0, 0, 3);
            command(player, "summon armor_stand " + (stand.getX() + 0.5) + " " + stand.getY() + " "
                    + (stand.getZ() + 0.5) + " {ShowArms:1b,NoBasePlate:1b,NoGravity:1b,Rotation:[0f,0f],"
                    + "Pose:{RightArm:[-18f,0f,0f]},HandItems:[{id:\"trunkline:cellphone\",count:1},{}]}");
            command(player, "summon item " + (stand.getX() - 1.5) + " " + stand.getY() + " " + (stand.getZ() + 0.5)
                    + " {Item:{id:\"trunkline:cellphone\",count:1},PickupDelay:32767,Age:-32768}");
        });
        time("noon");
        then(2, () -> Minecraft.getInstance().options.fov().set(70));
        for (var held : List.of(ModContent.CELLPHONE, net.minecraft.world.item.Items.COMPASS,
                net.minecraft.world.item.Items.CLOCK)) {
            var name = BuiltInRegistries.ITEM.getKey(held).getPath();
            server(2, player -> {
                player.getInventory().clearContent();
                player.getInventory().setItem(player.getInventory().selected, new ItemStack(held));
            });
            camera(1, hand, -5, 1.62, -6, -5, 1.62, 4);
            hud(true);
            shot(30, "hand_right_" + name);
        }
        hud(false);
        camera(1, hand, -5, 1.62, -6, -5, 1.2, 4);
        server(2, player -> {
            player.getInventory().clearContent();
            player.getInventory().setItem(player.getInventory().selected, new ItemStack(ModContent.CELLPHONE));
        });
        then(1, () -> Minecraft.getInstance().options.setCameraType(CameraType.THIRD_PERSON_FRONT));
        shot(20, "third_front");
        then(1, () -> Minecraft.getInstance().options.fov().set(30));
        shot(6, "third_close");
        then(1, () -> Minecraft.getInstance().options.fov().set(70));
        then(1, () -> Minecraft.getInstance().options.setCameraType(CameraType.THIRD_PERSON_BACK));
        shot(10, "third_back");
        then(1, () -> Minecraft.getInstance().options.setCameraType(CameraType.FIRST_PERSON));
        server(2, player -> {
            player.getInventory().clearContent();
            player.getInventory().offhand.set(0, new ItemStack(ModContent.CELLPHONE));
        });
        camera(1, hand, -5, 1.62, -6, -5, 1.62, 4);
        hud(true);
        shot(30, "hand_left_cellphone");
        hud(false);
        server(2, player -> player.getInventory().clearContent());
        // The stand faces south: its right hand is to the west.
        camera(1, hand, -1.4, 1.5, 3.9, 0.3, 0.8, 3.6);
        shot(20, "stand_side");
        camera(1, hand, -0.6, 1.8, 5.2, 0.3, 0.8, 3.5);
        shot(8, "stand_front");
        camera(1, hand, -1.0, 1.0, 2.4, -1.0, 0.1, 3.5);
        shot(8, "ground");
        camera(1, hand, 4.5, 1.5, 1.6, 4.5, 1.5, 4);
        shot(8, "frame");
        server(2, player -> {
            player.getInventory().clearContent();
            player.getInventory().setItem(0, new ItemStack(ModContent.CELLPHONE));
            player.getInventory().setItem(1, new ItemStack(ModContent.PHONE));
            player.getInventory().setItem(2, new ItemStack(ModContent.HANDSET));
            player.getInventory().setItem(3, new ItemStack(net.minecraft.world.item.Items.COMPASS));
            player.getInventory().setItem(4, new ItemStack(net.minecraft.world.item.Items.CLOCK));
            player.setGameMode(GameType.SURVIVAL);
        });
        hud(true);
        guiScale(4);
        then(10, () -> {
            var client = Minecraft.getInstance();
            client.setScreen(new InventoryScreen(client.player));
        });
        shot(20, "inventory");
        then(2, () -> Minecraft.getInstance().setScreen(null));
        guiScale(2);
        server(5, player -> {
            player.getInventory().clearContent();
            player.setGameMode(GameType.CREATIVE);
        });
        hud(false);
        then(2, () -> Minecraft.getInstance().options.fov().set(55));
        camera(1, desk, 2.5, 1.5, -1.0, 2.5, 0.2, 0.5);
        shot(30, "desk_front");
        camera(1, desk, 2.5, 1.5, 2.6, 2.5, 0.1, 0.5);
        shot(8, "desk_back");
        camera(1, desk, 0.5, 1.5, -1.0, 0.5, 0.2, 0.5);
        shot(8, "desk_ringing");
        camera(1, desk, -1.5, 1.5, -1.0, -1.5, 0.2, 0.4);
        shot(8, "desk_offhook");
        camera(1, desk, 0.5, 2.6, -2.8, 0.5, 0.1, 0.5);
        shot(8, "desk_row");
        camera(1, desk, 4.4, 1.6, 2.0, 2.4, 0.2, 0.7);
        shot(8, "desk_cable");
        camera(1, desk, 4.2, 0.9, 0.9, 2.4, 0.2, 0.9);
        shot(8, "desk_plug");
        camera(1, desk, 0.6, 0.95, -0.55, 0.5, 0.25, 0.5);
        shot(8, "desk_close");
        time("midnight");
        camera(1, desk, 0.5, 2.6, -2.8, 0.5, 0.1, 0.5);
        shot(12, "desk_night");
        time("noon");
        // The wall phone in each of its states, and the handset in a hand.
        camera(1, wall, 0.5, 1.7, -2.6, 0.5, 1.45, 0.8);
        shot(30, "wall_row");
        String[] names = { "wall_idle", "wall_ringing", "wall_offhook" };
        for (int i = 0; i < names.length; i++) {
            double x = 2.5 - 2 * i;
            camera(1, wall, x, 1.6, -0.45, x, 1.45, 1);
            shot(10, names[i]);
            camera(1, wall, x + 1.1, 1.8, -0.1, x, 1.4, 0.8);
            shot(8, names[i] + "_angle");
        }
        time("noon");
        then(2, () -> Minecraft.getInstance().options.fov().set(70));
        server(2, player -> {
            player.getInventory().clearContent();
            player.getInventory().setItem(player.getInventory().selected, new ItemStack(ModContent.HANDSET));
        });
        camera(1, hand, -5, 1.62, -6, -5, 1.62, 4);
        hud(true);
        shot(30, "handset_first");
        hud(false);
        camera(1, hand, -5, 1.62, -6, -5, 1.2, 4);
        then(1, () -> {
            Minecraft.getInstance().options.setCameraType(CameraType.THIRD_PERSON_FRONT);
            Minecraft.getInstance().options.fov().set(30);
        });
        shot(20, "handset_third");
        then(1, () -> {
            Minecraft.getInstance().options.setCameraType(CameraType.FIRST_PERSON);
            Minecraft.getInstance().options.fov().set(55);
        });
        server(2, player -> player.getInventory().clearContent());
    }

    /** Dyed cables beside each other, telephones on a wall and the fault light, lit. */
    private void polish() {
        var colours = new String[] { "red", "orange", "yellow", "lime", "light_blue", "purple", "white" };
        int cables = plot(player -> {
            var blocks = new Block[] { ModContent.COPPER_CABLE, ModContent.PATCH_CABLE, ModContent.FIBER_CABLE };
            for (int b = 0; b < blocks.length; b++) {
                for (int i = 0; i < colours.length; i++) {
                    var name = BuiltInRegistries.BLOCK.getKey(blocks[b]).getPath();
                    var state = parse(player, name + "[colour=" + colours[i] + "]");
                    int x = 8 - 6 * b;
                    for (int dx = 0; dx < 4; dx++) {
                        player.serverLevel().setBlock(at(x - dx, 0, i), state, QUIET);
                    }
                    for (int dx = 0; dx < 4; dx++) {
                        var pos = at(x - dx, 0, i);
                        player.serverLevel().setBlock(pos,
                                Block.updateFromNeighbourShapes(state, player.serverLevel(), pos), QUIET);
                    }
                }
            }
        });
        time("noon");
        camera(1, cables, 0.5, 6.5, -5.5, 0.5, 0, 3.5);
        shot(30, "cables_coloured");

        int phones = plot(player -> {
            for (int x = -4; x <= 4; x++) {
                for (int y = 0; y <= 2; y++) solid(player, at(x, y, 1), Blocks.SMOOTH_STONE);
            }
            var states = new String[] { "call=idle", "call=ringing,notice=true", "call=active" };
            for (int i = 0; i < states.length; i++) {
                put(player, at(2 - 2 * i, 1, 0), "phone[facing=north,wall=true,lights=idle," + states[i] + "]");
            }
        });
        camera(1, phones, 0.5, 1.9, -2.9, 0.5, 1.45, 0.8);
        shot(30, "wall_phones");
        camera(1, phones, 3.6, 2.1, -1.7, 0.6, 1.4, 0.7);
        shot(8, "wall_phones_angle");

        int faults = plot(player -> {
            var states = new String[] { "router[facing=north,lights=fault]", "network_switch[facing=north,lights=fault]",
                    "server_rack[facing=north,lights=fault]", "phone[facing=north,lights=fault]",
                    "fax_machine[facing=north,lights=fault]" };
            for (int i = 0; i < states.length; i++) put(player, at(4 - 2 * i, 0, 0), states[i]);
        });
        camera(1, faults, 0.5, 2.2, -4.6, 0.5, 0.3, 0.5);
        shot(30, "fault_day");
        // Half a second later: the dark phase of one of the two is the dim red.
        shot(10, "fault_day2");
        time("midnight");
        shot(12, "fault_night");
        shot(10, "fault_night2");
        time("noon");
    }

    /** A network which works, photographed with what the status lights make of it. Built after the rest. */
    private void live() {
        int number = plots++;
        server(1, player -> {
            plot = number;
            ground(player);
            var level = player.serverLevel();
            place(player, at(2, 0, 2), "router[facing=north]");
            level.setBlockAndUpdate(at(1, 0, 2), ModContent.COPPER_CABLE.defaultBlockState());
            place(player, at(0, 0, 2), "network_switch[facing=north]");
            level.setBlockAndUpdate(at(-1, 0, 2), ModContent.COPPER_CABLE.defaultBlockState());
            place(player, at(-2, 0, 2), "network_interface[facing=north]");
            CellTests.startComputer(player, at(-2, 0, 1), "while true do sleep(5) end");
            level.setBlockAndUpdate(at(0, 0, 3), ModContent.COPPER_CABLE.defaultBlockState());
            place(player, at(0, 0, 4), "phone[facing=north]");
            level.setBlockAndUpdate(at(2, 0, 3), ModContent.COPPER_CABLE.defaultBlockState());
            place(player, at(2, 0, 4), "access_point[face=down,facing=north]");
            level.setBlockAndUpdate(at(3, 0, 2), ModContent.COPPER_CABLE.defaultBlockState());
            place(player, at(4, 0, 2), "radio_tower[facing=north]");
            place(player, at(4, 1, 2), "tower_mast");
            place(player, at(-4, 0, 2), "router[facing=north]");
            place(player, at(2, 0, 1), "signal_lamp[face=south]");
        });
        time("noon");
        hud(false);
        camera(1, number, 1.0, 3.4, -2.6, 0.7, 0, 2.6);
        // How often each block changes its state in 20 seconds, once the set has settled.
        var seen = new java.util.HashMap<BlockPos, BlockState>();
        var changes = new java.util.TreeMap<String, Integer>();
        shot(120, "live");
        for (int t = 0; t < 100; t++) {
            server(4, player -> {
                plot = number;
                for (var pos : BlockPos.betweenClosed(at(-4, 0, 1), at(4, 1, 4))) {
                    var state = player.serverLevel().getBlockState(pos);
                    var before = seen.put(pos.immutable(), state);
                    if (before != null && before != state) changes.merge(state.getBlock().toString(), 1, Integer::sum);
                }
            });
        }
        server(1, player -> {
            LOG.info("State changes in 20 s: {}", changes);
            seen.values().stream().filter(s -> !s.isAir()).forEach(s -> LOG.info("Live state {}", s));
        });
        time("midnight");
        shot(20, "live_night");
    }

    private void place(ServerPlayer player, BlockPos pos, String state) {
        var level = player.serverLevel();
        var next = parse(player, state);
        level.setBlockAndUpdate(pos, next);
        if (level.getBlockEntity(pos) instanceof DeviceBlockEntity entity) {
            entity.setOwner(player.getUUID());
            NetworkService.current().blockPlaced(level, pos, (NetworkBlock) next.getBlock(), player.getUUID());
        }
    }
}
