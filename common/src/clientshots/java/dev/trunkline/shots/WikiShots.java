package dev.trunkline.shots;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.platform.Lighting;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.VertexSorting;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import dev.trunkline.client.ui.KitScreen;
import dev.trunkline.mod.block.DeviceBlockEntity;
import dev.trunkline.mod.block.NetworkBlock;
import dev.trunkline.mod.net.NetworkService;
import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.renderer.blockentity.ChestRenderer;
import net.minecraft.commands.CommandSource;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Difficulty;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;

/**
 * Development tool, never shipped. The {@code wiki ...} commands of {@link InputDriver}, which take the wiki's
 * pictures for {@code scripts/wiki_pictures.py}: item renders with a transparent background, and views and screens
 * in a throwaway flat world. Positions are relative to the current origin, which is set by {@code wiki origin}.
 */
final class WikiShots {
    private static final int ITEM_SIZE = 256;
    /** Height of the first air block of the flat world. */
    private static final int GROUND = -60;
    private static final int SCENE_WIDTH = 1280;

    private static BlockPos origin = new BlockPos(0, GROUND, 0);

    private WikiShots() {
    }

    static void run(Minecraft client, Path drive, String line, Consumer<String> out)
            throws IOException, CommandSyntaxException {
        var parts = line.split(" ", 2);
        var rest = parts.length > 1 ? parts[1] : "";
        var args = rest.split(" ");
        switch (parts[0]) {
            case "status" -> out.accept(client.player != null && client.level != null
                    && client.getSingleplayerServer() != null && client.getOverlay() == null ? "in-world"
                    : client.screen instanceof TitleScreen && client.getOverlay() == null ? "title" : "loading");
            case "world" -> createWorld(client);
            case "setup" -> setup(client, out);
            case "origin" -> origin(client, Integer.parseInt(args[0]), Integer.parseInt(args[1]));
            case "cmd" -> command(client, rest, out);
            case "place" -> place(client, position(args, 0), rest.split(" ", 4)[3]);
            case "camera" -> camera(client, vector(args, 0), vector(args, 3));
            case "use" -> client.gameMode.useItemOn(client.player, InteractionHand.MAIN_HAND, new BlockHitResult(
                    Vec3.atCenterOf(position(args, 0)),
                    args.length > 3 ? Direction.byName(args[3]) : Direction.NORTH, position(args, 0), false));
            case "useitem" -> client.gameMode.useItem(client.player, InteractionHand.MAIN_HAND);
            case "items" -> items(client, drive.resolve("item"), args, out);
            case "shot" -> shot(client, drive, args, out);
            default -> throw new IllegalArgumentException("unknown wiki command");
        }
    }

    // ---- the world ----

    private static void createWorld(Minecraft client) {
        var name = "wiki-" + System.currentTimeMillis();
        var settings = new LevelSettings(name, GameType.CREATIVE, false, Difficulty.PEACEFUL, true, new GameRules(),
                WorldDataConfiguration.DEFAULT);
        client.createWorldOpenFlows().createFreshLevel(name, settings, new WorldOptions(1L, false, false),
                registries -> registries.registryOrThrow(Registries.WORLD_PRESET)
                        .getHolderOrThrow(WorldPresets.FLAT).value().createWorldDimensions(),
                client.screen);
    }

    /**
     * Around Christmas the game draws chests as presents, which is not what a player sees the rest of the year.
     * The pictures always show the everyday chest.
     */
    private static void plainChests(Minecraft client) {
        var renderer = client.getBlockEntityRenderDispatcher()
                .getRenderer(new ChestBlockEntity(BlockPos.ZERO, Blocks.CHEST.defaultBlockState()));
        try {
            Field field = ChestRenderer.class.getDeclaredField("xmasTextures");
            field.setAccessible(true);
            field.setBoolean(renderer, false);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void setup(Minecraft client, Consumer<String> out) {
        plainChests(client);
        for (var line : List.of("gamerule doDaylightCycle false", "gamerule doWeatherCycle false",
                "gamerule doMobSpawning false", "gamerule randomTickSpeed 0", "gamerule sendCommandFeedback false",
                "gamerule announceAdvancements false", "time set noon", "weather clear")) {
            command(client, line, out);
        }
    }

    private static <T> T onServer(Minecraft client, Supplier<T> action) {
        return client.getSingleplayerServer().submit(action).join();
    }

    private static ServerPlayer serverPlayer(Minecraft client) {
        return client.getSingleplayerServer().getPlayerList().getPlayer(client.player.getUUID());
    }

    /** A fresh patch of ground for the next picture: nothing of an earlier one is near it. */
    private static void origin(Minecraft client, int x, int z) {
        origin = new BlockPos(x, GROUND, z);
        onServer(client, () -> {
            var player = serverPlayer(client);
            player.setGameMode(GameType.CREATIVE);
            player.getInventory().clearContent();
            fly(player, origin.getX() + 0.5, GROUND + 1, origin.getZ() + 0.5, 0, 20);
            var animals = new ArrayList<Entity>();
            player.serverLevel().getAllEntities().forEach(entity -> {
                if (!(entity instanceof Player)) animals.add(entity);
            });
            animals.forEach(Entity::discard);
            return null;
        });
        client.gui.getChat().clearMessages(false);
    }

    private static void fly(ServerPlayer player, double x, double y, double z, float yaw, float pitch) {
        player.getAbilities().flying = true;
        player.onUpdateAbilities();
        player.teleportTo(player.serverLevel(), x, y, z, yaw, pitch);
    }

    /** Runs a server command as the console standing at the origin, so that {@code ~} is relative to it. */
    private static void command(Minecraft client, String command, Consumer<String> out) {
        var said = new ArrayList<String>();
        boolean[] succeeded = { false };
        onServer(client, () -> {
            var server = client.getSingleplayerServer();
            var listener = new CommandSource() {
                @Override
                public void sendSystemMessage(Component message) {
                    said.add(message.getString());
                }

                @Override
                public boolean acceptsSuccess() {
                    return true;
                }

                @Override
                public boolean acceptsFailure() {
                    return true;
                }

                @Override
                public boolean shouldInformAdmins() {
                    return false;
                }
            };
            CommandSourceStack source = server.createCommandSourceStack().withSource(listener)
                    .withPosition(Vec3.atLowerCornerOf(origin))
                    .withCallback((success, result) -> succeeded[0] |= success);
            server.getCommands().performPrefixedCommand(source, command);
            return null;
        });
        said.forEach(message -> out.accept("server: " + message));
        if (!succeeded[0]) throw new IllegalStateException("the command failed: " + command);
    }

    private static int relative(String text, int base) {
        return base + Integer.parseInt(text);
    }

    private static BlockPos position(String[] args, int from) {
        return new BlockPos(relative(args[from], origin.getX()), relative(args[from + 1], origin.getY()),
                relative(args[from + 2], origin.getZ()));
    }

    private static Vec3 vector(String[] args, int from) {
        return new Vec3(origin.getX() + Double.parseDouble(args[from]), origin.getY() + Double.parseDouble(args[from + 1]),
                origin.getZ() + Double.parseDouble(args[from + 2]));
    }

    /** A block with the player as its owner, which {@code /setblock} would not record. */
    private static void place(Minecraft client, BlockPos pos, String text) throws CommandSyntaxException {
        var lookup = client.getSingleplayerServer().registryAccess().lookupOrThrow(Registries.BLOCK);
        var state = BlockStateParser.parseForBlock(lookup, text, false).blockState();
        onServer(client, () -> {
            var player = serverPlayer(client);
            var level = player.serverLevel();
            level.setBlockAndUpdate(pos, state);
            if (level.getBlockEntity(pos) instanceof DeviceBlockEntity entity) {
                entity.setOwner(player.getUUID());
                NetworkService.current().blockPlaced(level, pos, (NetworkBlock) state.getBlock(), player.getUUID());
            }
            return null;
        });
    }

    /** Puts the player's feet at {@code from} and turns the eyes to {@code to}. */
    private static void camera(Minecraft client, Vec3 from, Vec3 to) {
        var delta = to.subtract(from.x, from.y + 1.62, from.z);
        float yaw = (float) Math.toDegrees(Math.atan2(-delta.x, delta.z));
        float pitch = (float) Math.toDegrees(-Math.atan2(delta.y, Math.sqrt(delta.x * delta.x + delta.z * delta.z)));
        onServer(client, () -> {
            fly(serverPlayer(client), from.x, from.y, from.z, yaw, pitch);
            return null;
        });
    }

    // ---- item renders ----

    private static void items(Minecraft client, Path directory, String[] ids, Consumer<String> out)
            throws IOException {
        plainChests(client);
        RenderTarget target = new TextureTarget(ITEM_SIZE, ITEM_SIZE, true, Minecraft.ON_OSX);
        try {
            for (var id : ids) {
                var key = ResourceLocation.parse(id);
                var item = BuiltInRegistries.ITEM.getOptional(key).orElse(null);
                if (item == null) {
                    out.accept("MISSING " + id);
                    continue;
                }
                var file = directory.resolve(key.getNamespace()).resolve(key.getPath() + ".png");
                Files.createDirectories(file.getParent());
                var stack = new ItemStack(item);
                // Margin in slot units; only a model which reaches past its slot gets one.
                var image = render(client, target, stack, 0);
                for (int margin = 2; touchesEdge(image) && margin <= 8; margin += 2) {
                    image.close();
                    image = render(client, target, stack, margin);
                }
                try (var done = image) {
                    done.writeToFile(file);
                }
                out.accept("item " + id);
            }
        } finally {
            target.destroyBuffers();
            client.getMainRenderTarget().bindWrite(true);
        }
    }

    private static NativeImage render(Minecraft client, RenderTarget target, ItemStack stack, int margin) {
        target.setClearColor(0, 0, 0, 0);
        target.clear(Minecraft.ON_OSX);
        target.bindWrite(true);
        RenderSystem.backupProjectionMatrix();
        RenderSystem.setProjectionMatrix(
                new Matrix4f().setOrtho(-margin, 16 + margin, 16 + margin, -margin, 1000, 21000),
                VertexSorting.ORTHOGRAPHIC_Z);
        var view = RenderSystem.getModelViewStack();
        view.pushMatrix();
        view.identity();
        view.translation(0, 0, -11000);
        RenderSystem.applyModelViewMatrix();
        try {
            RenderSystem.setShaderColor(1, 1, 1, 1);
            Lighting.setupFor3DItems();
            var graphics = new GuiGraphics(client, client.renderBuffers().bufferSource());
            graphics.renderItem(stack, 0, 0);
            graphics.flush();
        } finally {
            view.popMatrix();
            RenderSystem.applyModelViewMatrix();
            RenderSystem.restoreProjectionMatrix();
        }
        var image = new NativeImage(ITEM_SIZE, ITEM_SIZE, false);
        RenderSystem.bindTexture(target.getColorTextureId());
        // false: keep the alpha channel, which a screenshot would make opaque.
        image.downloadTexture(0, false);
        image.flipY();
        return image;
    }

    private static boolean touchesEdge(NativeImage image) {
        for (int i = 0; i < ITEM_SIZE; i++) {
            if ((image.getPixelRGBA(i, 0) >>> 24) != 0 || (image.getPixelRGBA(i, ITEM_SIZE - 1) >>> 24) != 0
                    || (image.getPixelRGBA(0, i) >>> 24) != 0 || (image.getPixelRGBA(ITEM_SIZE - 1, i) >>> 24) != 0) {
                return true;
            }
        }
        return false;
    }

    // ---- views and screens ----

    /**
     * {@code shot scene|screen ID [full|panel|X Y W H]}: a view is the whole frame, at most 1280 wide; a screen is
     * cut to its panel unless a rectangle (in GUI units) or {@code full} is given.
     */
    private static void shot(Minecraft client, Path drive, String[] args, Consumer<String> out) throws IOException {
        var kind = args[0];
        if (!kind.equals("scene") && !kind.equals("screen")) throw new IllegalArgumentException("scene or screen");
        if (kind.equals("screen") && client.screen == null) throw new IllegalStateException("no screen is open");
        if (kind.equals("scene") && client.screen != null) throw new IllegalStateException("a screen is open");
        var file = drive.resolve(kind).resolve(args[1] + ".png");
        Files.createDirectories(file.getParent());
        try (var frame = Screenshot.takeScreenshot(client.getMainRenderTarget())) {
            var box = new int[] { 0, 0, frame.getWidth(), frame.getHeight() };
            double scale = client.getWindow().getGuiScale();
            int[] gui = null;
            if (args.length == 6) {
                gui = new int[] { Integer.parseInt(args[2]), Integer.parseInt(args[3]), Integer.parseInt(args[4]),
                        Integer.parseInt(args[5]) };
            } else if (kind.equals("screen") && !(args.length > 2 && args[2].equals("full"))) {
                gui = panel(client);
                if (gui == null) out.accept("no panel found; the whole frame is kept");
            }
            if (gui != null) {
                box[0] = Math.max(0, (int) (gui[0] * scale));
                box[1] = Math.max(0, (int) (gui[1] * scale));
                box[2] = Math.min(frame.getWidth() - box[0], (int) (gui[2] * scale));
                box[3] = Math.min(frame.getHeight() - box[1], (int) (gui[3] * scale));
            }
            int width = kind.equals("scene") ? Math.min(SCENE_WIDTH, box[2]) : box[2];
            int height = Math.max(1, box[3] * width / box[2]);
            try (var picture = new NativeImage(width, height, false)) {
                frame.resizeSubRectTo(box[0], box[1], box[2], box[3], picture);
                picture.writeToFile(file);
            }
            out.accept("shot " + kind + " " + args[1] + " " + width + "x" + height);
        }
    }

    /** The open screen's panel in GUI units: a container's background, or what a device screen draws. */
    private static int[] panel(Minecraft client) {
        if (client.screen instanceof KitScreen kit) {
            int left = Integer.MAX_VALUE, top = Integer.MAX_VALUE, right = 0, bottom = 0;
            for (var child : kit.rootComponent().children()) {
                if (child.width() >= client.screen.width && child.height() >= client.screen.height) continue;
                left = Math.min(left, child.x());
                top = Math.min(top, child.y());
                right = Math.max(right, child.x() + child.width());
                bottom = Math.max(bottom, child.y() + child.height());
            }
            return right > left && bottom > top ? new int[] { left, top, right - left, bottom - top } : null;
        }
        if (client.screen instanceof AbstractContainerScreen<?> container) {
            int width = number(container, "imageWidth"), height = number(container, "imageHeight");
            if (width > 0 && height > 0) {
                return new int[] { number(container, "leftPos"), number(container, "topPos"), width, height };
            }
        }
        return null;
    }

    private static int number(AbstractContainerScreen<?> screen, String name) {
        try {
            Field field = AbstractContainerScreen.class.getDeclaredField(name);
            field.setAccessible(true);
            return field.getInt(screen);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }
}
