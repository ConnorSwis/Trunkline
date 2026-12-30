package dev.trunkline.shots;

import dev.trunkline.mod.ModContent;
import dev.trunkline.mod.block.DeviceBlockEntity;
import dev.trunkline.mod.block.NetworkBlock;
import dev.trunkline.mod.item.AnalyzerItem;
import dev.trunkline.mod.net.NetworkService;
import dev.trunkline.mod.net.Positions;
import java.io.File;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Difficulty;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.HorizontalDirectionalBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Development tool, never shipped. Creates a world in the isolated run directory, builds one of everything,
 * writes screenshots to the directory named by {@code -Dtrunkline.shots}, then quits.
 */
public final class ShotRunner {
    private static final Logger LOG = LoggerFactory.getLogger("trunkline-shots");

    private record Step(int delay, BooleanSupplier ready, Runnable action) {
    }

    private final ArrayDeque<Step> steps = new ArrayDeque<>();
    private File directory;
    private int waited;
    private boolean started;
    private BlockPos base;

    void install() {
        var target = System.getProperty("trunkline.shots");
        if (target == null) return;
        directory = new File(target);
        directory.mkdirs();
        Harness.onTick(this::tick);
    }

    private void tick(Minecraft client) {
        if (!started) {
            if (!(client.screen instanceof TitleScreen) || client.getOverlay() != null) return;
            started = true;
            // Hidden like the other scripts' windows: a person may be working beside it.
            org.lwjgl.glfw.GLFW.glfwHideWindow(client.getWindow().getWindow());
            createWorld(client);
            script(client);
            return;
        }
        if (client.player == null || client.level == null || client.getSingleplayerServer() == null) return;
        var step = steps.peek();
        if (step == null) return;
        if (++waited < step.delay) return;
        if (!step.ready.getAsBoolean()) {
            if (waited > 1200) {
                LOG.error("A step never became ready; giving up");
                client.stop();
            }
            return;
        }
        steps.poll();
        waited = 0;
        try {
            step.action.run();
        } catch (RuntimeException e) {
            LOG.error("Screenshot step failed", e);
            client.stop();
        }
    }

    private void createWorld(Minecraft client) {
        client.options.pauseOnLostFocus = false;
        var name = "trunkline-shots-" + System.currentTimeMillis();
        var settings = new LevelSettings(name, GameType.CREATIVE, false, Difficulty.PEACEFUL, true, new GameRules(),
                WorldDataConfiguration.DEFAULT);
        client.createWorldOpenFlows().createFreshLevel(name, settings, new WorldOptions(1L, false, false),
                registries -> registries.registryOrThrow(Registries.WORLD_PRESET)
                        .getHolderOrThrow(WorldPresets.FLAT).value().createWorldDimensions(),
                client.screen);
    }

    private void then(int delay, Runnable action) {
        steps.add(new Step(delay, () -> true, action));
    }

    private void server(Minecraft client, int delay, java.util.function.Consumer<ServerPlayer> action) {
        then(delay, () -> {
            var server = client.getSingleplayerServer();
            var id = client.player.getUUID();
            server.execute(() -> {
                try {
                    action.accept(server.getPlayerList().getPlayer(id));
                } catch (RuntimeException e) {
                    LOG.error("Server step failed", e);
                }
            });
        });
    }

    private void shot(Minecraft client, int delay, String name) {
        then(delay, () -> {
            try (var image = Screenshot.takeScreenshot(client.getMainRenderTarget())) {
                image.writeToFile(new File(directory, name + ".png"));
                LOG.info("Wrote {}", name);
            } catch (IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        });
    }

    private static void command(ServerPlayer player, String command) {
        player.server.getCommands().performPrefixedCommand(player.server.createCommandSourceStack(), command);
    }

    private BlockPos at(int x, int y, int z) {
        return base.offset(x, y, z);
    }

    private void place(ServerPlayer player, BlockPos pos, Block block) {
        place(player, pos, block.defaultBlockState());
    }

    private void place(ServerPlayer player, BlockPos pos, BlockState state) {
        var level = player.serverLevel();
        level.setBlockAndUpdate(pos, state);
        if (level.getBlockEntity(pos) instanceof DeviceBlockEntity entity) {
            entity.setOwner(player.getUUID());
            NetworkService.current().blockPlaced(level, pos, (NetworkBlock) state.getBlock(), player.getUUID());
        }
    }

    /** Stands the player at a spot, looking at a block. */
    private static void look(ServerPlayer player, double x, double y, double z, BlockPos target) {
        double dx = target.getX() + 0.5 - x, dy = target.getY() + 0.5 - (y + 1.62), dz = target.getZ() + 0.5 - z;
        float yaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
        float pitch = (float) Math.toDegrees(-Math.atan2(dy, Math.sqrt(dx * dx + dz * dz)));
        player.getAbilities().flying = true;
        player.onUpdateAbilities();
        player.teleportTo(player.serverLevel(), x, y, z, yaw, pitch);
    }

    private void build(ServerPlayer player) {
        base = player.blockPosition();
        for (var rule : List.of("doDaylightCycle false", "doWeatherCycle false", "doMobSpawning false")) {
            command(player, "gamerule " + rule);
        }
        command(player, "time set noon");
        // Front row: every block, side by side.
        Block[] row = { ModContent.NETWORK_INTERFACE, ModContent.NETWORK_SWITCH, ModContent.ROUTER,
                ModContent.REGISTRY_NODE, ModContent.SERVER_RACK, ModContent.ACCESS_POINT, ModContent.RADIO_TOWER,
                ModContent.BACKBONE_TERMINAL, ModContent.PHONE };
        for (int i = 0; i < row.length; i++) place(player, at(-8 + i * 2, 0, 6), row[i].defaultBlockState());
        for (int y = 1; y <= 3; y++) place(player, at(4, y, 6), ModContent.TOWER_MAST);
        for (int x = -8; x <= 8; x += 2) place(player, at(x + 1, 0, 6), x < 0 ? ModContent.COPPER_CABLE : ModContent.FIBER_CABLE);
        // A small telephone network behind it.
        place(player, at(0, 0, 11), ModContent.ROUTER);
        place(player, at(-1, 0, 11), ModContent.COPPER_CABLE);
        place(player, at(1, 0, 11), ModContent.COPPER_CABLE);
        var facing = ModContent.PHONE.defaultBlockState().setValue(HorizontalDirectionalBlock.FACING, Direction.NORTH);
        place(player, at(-2, 0, 11), facing);
        place(player, at(2, 0, 11), facing);
        // The pocket phone's radio network, on the router's south port.
        place(player, at(0, 0, 12), ModContent.ACCESS_POINT);
        NetworkService.current().changeSettings(Positions.node(player.level(), at(0, 0, 12)), Map.of("ssid", "shots-pocket"));
    }

    private void closeScreen(Minecraft client) {
        then(2, () -> client.setScreen(null));
    }

    private void script(Minecraft client) {
        server(client, 60, this::build);
        server(client, 40, player -> look(player, base.getX() + 0.5, base.getY() + 2, base.getZ() - 1.5, at(0, 0, 6)));
        then(1, () -> client.options.hideGui = true);
        shot(client, 60, "blocks_row");
        server(client, 1, player -> look(player, base.getX() - 3.5, base.getY() + 0.5, base.getZ() + 3.2, at(-5, 0, 6)));
        shot(client, 20, "blocks_left");
        server(client, 1, player -> look(player, base.getX() + 4.5, base.getY() + 0.5, base.getZ() + 2.5, at(5, 1, 6)));
        shot(client, 20, "blocks_radio_and_phone");
        then(1, () -> client.options.hideGui = false);

        then(20, () -> items(client));
    }

    /** The analyzer's chat report, and every item icon. The screens are photographed by the screen tests. */
    private void items(Minecraft client) {
        server(client, 5, player -> {
            var service = NetworkService.current();
            player.getInventory().setItem(player.getInventory().selected, new ItemStack(ModContent.NETWORK_ANALYZER));
            var cable = at(-9, 0, 6);
            player.serverLevel().setBlockAndUpdate(cable, Blocks.AIR.defaultBlockState());
            look(player, base.getX() - 7.5, base.getY(), base.getZ() + 4.5, at(-8, 0, 6));
            AnalyzerItem.report(service, player, ModContent.NETWORK_INTERFACE.getName(),
                    Positions.node(player.level(), at(-8, 0, 6))).forEach(player::sendSystemMessage);
        });
        then(20, () -> client.setScreen(new ChatScreen("")));
        shot(client, 10, "analyzer_report");
        closeScreen(client);

        server(client, 5, player -> {
            player.getInventory().clearContent();
            var slot = 9;
            for (var block : ModContent.blocks()) player.getInventory().setItem(slot++, new ItemStack(block));
            for (var item : ModContent.items()) player.getInventory().setItem(slot++, new ItemStack(item));
            player.setGameMode(GameType.SURVIVAL);
        });
        then(20, () -> client.setScreen(new InventoryScreen(client.player)));
        shot(client, 20, "items_inventory");
        closeScreen(client);
        then(20, () -> {
            LOG.info("Screenshots finished");
            client.stop();
        });
    }
}
