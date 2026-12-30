package dev.trunkline.shots;

import dev.trunkline.client.fax.FaxPageScreen;
import dev.trunkline.client.fax.FaxScreen;
import dev.trunkline.core.fax.FaxDocument;
import dev.trunkline.core.fax.ReceivedFax;
import dev.trunkline.mod.ModContent;
import dev.trunkline.mod.fax.FaxAction;
import dev.trunkline.mod.fax.FaxBlockEntity;
import dev.trunkline.mod.fax.FaxLibrary;
import dev.trunkline.mod.fax.FaxScreens;
import dev.trunkline.mod.net.NetworkService;
import dev.trunkline.mod.net.Positions;
import java.io.File;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.Filterable;
import net.minecraft.world.Difficulty;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.WrittenBookContent;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.glfw.GLFW;
import org.slf4j.LoggerFactory;

/**
 * Development tool, never shipped. With {@code -Dtrunkline.fax=DIR} it opens the fax machine's screen and a
 * printed page in a real client, takes screenshots into DIR and quits. The window is hidden.
 */
public final class FaxShots {
    private record Step(int delay, Runnable action) {
    }

    private final ArrayDeque<Step> steps = new ArrayDeque<>();
    private File directory;
    private int waited;
    private boolean started;
    private volatile BlockPos pos;

    void install() {
        var target = System.getProperty("trunkline.fax");
        if (target == null) return;
        directory = new File(target);
        directory.mkdirs();
        Harness.onTick(this::tick);
    }

    private void tick(Minecraft client) {
        if (!started) {
            if (!(client.screen instanceof TitleScreen) || client.getOverlay() != null) return;
            started = true;
            GLFW.glfwHideWindow(client.getWindow().getWindow());
            client.options.pauseOnLostFocus = false;
            client.getTutorial().setStep(net.minecraft.client.tutorial.TutorialSteps.NONE);
            var settings = new LevelSettings("trunkline-fax-" + System.currentTimeMillis(), GameType.CREATIVE, false,
                    Difficulty.PEACEFUL, false, new GameRules(), WorldDataConfiguration.DEFAULT);
            script();
            client.createWorldOpenFlows().createFreshLevel(settings.levelName(), settings,
                    new WorldOptions(1L, false, false), registries -> registries
                            .registryOrThrow(Registries.WORLD_PRESET).getHolderOrThrow(WorldPresets.FLAT).value()
                            .createWorldDimensions(), client.screen);
            return;
        }
        client.setWindowActive(true);
        if (client.player == null || client.level == null || client.getSingleplayerServer() == null) return;
        var step = steps.peek();
        if (step == null || ++waited < step.delay) return;
        steps.poll();
        waited = 0;
        try {
            step.action.run();
        } catch (RuntimeException e) {
            LoggerFactory.getLogger("trunkline-fax-shots").error("Step failed", e);
            client.stop();
        }
    }

    private void then(int delay, Runnable action) {
        steps.add(new Step(delay, action));
    }

    private void server(int delay, Consumer<ServerPlayer> action) {
        then(delay, () -> {
            var server = Minecraft.getInstance().getSingleplayerServer();
            var id = Minecraft.getInstance().player.getUUID();
            server.execute(() -> action.accept(server.getPlayerList().getPlayer(id)));
        });
    }

    private void shot(String name) {
        then(20, () -> {
            try (var image = Screenshot.takeScreenshot(Minecraft.getInstance().getMainRenderTarget())) {
                image.writeToFile(new File(directory, name + ".png"));
            } catch (IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        });
    }

    private static FaxScreen screen() {
        return (FaxScreen) Minecraft.getInstance().screen;
    }

    private static Component line(String text) {
        return Component.literal(text);
    }

    private void script() {
        server(60, player -> {
            var level = player.serverLevel();
            pos = player.blockPosition().offset(0, 0, 2);
            level.setBlockAndUpdate(pos, ModContent.FAX_MACHINE.defaultBlockState());
            var fax = (FaxBlockEntity) level.getBlockEntity(pos);
            fax.setOwner(player.getUUID());
            var service = NetworkService.current();
            var node = Positions.node(level, pos);
            service.blockPlaced(level, pos, (dev.trunkline.mod.block.NetworkBlock) ModContent.FAX_MACHINE,
                    player.getUUID());
            service.faxes().blockPresent(node);
            var book = new ItemStack(Items.WRITTEN_BOOK);
            book.set(DataComponents.WRITTEN_BOOK_CONTENT, new WrittenBookContent(Filterable.passThrough("Price list"),
                    "Miller", 0, List.of(Filterable.passThrough(line("Bread 2 emeralds"))), true));
            fax.setItem(FaxBlockEntity.DOCUMENT, book);
            fax.setItem(FaxBlockEntity.PAPER, new ItemStack(Items.PAPER, 8));
            fax.setItem(FaxBlockEntity.INK, new ItemStack(Items.BLACK_DYE, 8));
            service.faxes().library().inbox(FaxLibrary.key(node), 16).store(new ReceivedFax(
                    UUID.randomUUID().toString(), "201@acme.craft", "200@acme.craft",
                    new FaxDocument("Order for Friday", List.of("Dear miller,\n\nplease send two sacks of flour to "
                            + "the bakery on Friday.\n\nThank you,\nBram", "Second page.")),
                    System.currentTimeMillis(), System.currentTimeMillis(), true));
        });
        // Long enough for both pages to print.
        server(80, player -> player.gameMode.useItemOn(player, player.serverLevel(), ItemStack.EMPTY,
                InteractionHand.MAIN_HAND, new BlockHitResult(Vec3.atCenterOf(pos), Direction.UP, pos, false)));
        server(20, player -> {
            FaxScreens.act(player, new FaxAction.SaveContact("Bakery", "201@acme.craft"));
        });
        for (var size : new int[][] { { 1280, 720, 3 }, { 1280, 960, 4 } }) {
            var tag = size[2] == 3 ? "720p" : "320x240";
            then(10, () -> {
                var window = Minecraft.getInstance().getWindow();
                double ratio = window.getScreenWidth() == 0 ? 1
                        : (double) window.getWidth() / window.getScreenWidth();
                GLFW.glfwSetWindowSize(window.getWindow(), (int) (size[0] / ratio), (int) (size[1] / ratio));
                Minecraft.getInstance().options.guiScale().set(size[2]);
                Minecraft.getInstance().resizeDisplay();
            });
            then(10, () -> {
                Minecraft.getInstance().resizeDisplay();
                screen().show("send");
            });
            shot("fax-send-" + tag);
            then(2, () -> screen().show("inbox"));
            shot("fax-inbox-" + tag);
            server(2, player -> FaxScreens.act(player, new FaxAction.Read(1)));
            shot("fax-reading-" + tag);
            then(2, () -> screen().show("setup"));
            shot("fax-setup-" + tag);
        }
        server(10, player -> {
            var fax = (FaxBlockEntity) player.serverLevel().getBlockEntity(pos);
            player.closeContainer();
            player.setItemInHand(InteractionHand.MAIN_HAND, fax.getItem(FaxBlockEntity.OUTPUT).copy());
        });
        then(20, () -> {
            var client = Minecraft.getInstance();
            client.gameMode.useItem(client.player, InteractionHand.MAIN_HAND);
        });
        shot("fax-page-320x240");
        then(10, () -> {
            var client = Minecraft.getInstance();
            LoggerFactory.getLogger("trunkline-fax-shots").info("Page screen open: {}",
                    client.screen instanceof FaxPageScreen);
            client.stop();
        });
    }
}
