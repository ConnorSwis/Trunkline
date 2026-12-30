package dev.trunkline.shots;

import dev.trunkline.client.ui.KitScreen;
import dev.trunkline.mod.ModContent;
import java.io.File;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Difficulty;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraft.world.phys.BlockHitResult;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Development tool, never shipped. With {@code -Dtrunkline.gui=DIR} it builds a small network in a new flat world,
 * right-clicks each device and pictures every page of its screen at 427 by 240, then quits.
 * {@code -Dtrunkline.gui.only=router,switch} narrows it down.
 */
public final class GuiShots {
    private static final Logger LOG = LoggerFactory.getLogger("trunkline-gui-shots");

    private final ArrayDeque<Runnable> steps = new ArrayDeque<>();
    private File directory;
    private boolean started;
    private boolean planned;
    private int wait;

    public void install() {
        var target = System.getProperty("trunkline.gui");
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
            var settings = new LevelSettings("trunkline-gui-" + System.currentTimeMillis(), GameType.CREATIVE,
                    false, Difficulty.PEACEFUL, true, new GameRules(), WorldDataConfiguration.DEFAULT);
            client.createWorldOpenFlows().createFreshLevel(settings.levelName(), settings,
                    new WorldOptions(1L, false, false), registries -> registries
                            .registryOrThrow(Registries.WORLD_PRESET).getHolderOrThrow(WorldPresets.FLAT).value()
                            .createWorldDimensions(), client.screen);
            return;
        }
        client.setWindowActive(true);
        if (client.player == null || client.level == null || client.getSingleplayerServer() == null) return;
        if (!planned) {
            planned = true;
            plan();
            wait = 60;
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
            LOG.error("Step failed", e);
        }
    }

    private BlockPos base;

    private record Device(String name, int x, int z) {
    }

    private final List<Device> devices = new ArrayList<>();

    private void onServer(java.util.function.Consumer<ServerPlayer> work) {
        var server = mc().getSingleplayerServer();
        server.execute(() -> work.accept(server.getPlayerList().getPlayers().getFirst()));
    }

    private void build(ServerPlayer player) {
        var level = player.serverLevel();
        var at = base;
        // A router with a switch, an access point and a tower on it; the rest around the switch.
        place(player, ModContent.ROUTER, at.offset(0, 0, 0));
        place(player, ModContent.COPPER_CABLE, at.offset(1, 0, 0));
        place(player, ModContent.NETWORK_SWITCH, at.offset(2, 0, 0));
        place(player, ModContent.COPPER_CABLE, at.offset(-1, 0, 0));
        place(player, ModContent.ACCESS_POINT, at.offset(-2, 0, 0));
        place(player, ModContent.COPPER_CABLE, at.offset(0, 0, -1));
        place(player, ModContent.NETWORK_INTERFACE, at.offset(0, 0, -2));
        place(player, ModContent.REGISTRY_NODE, at.offset(2, 0, -1));
        place(player, ModContent.PHONE, at.offset(2, 0, 1));
        place(player, ModContent.COPPER_CABLE, at.offset(3, 0, 0));
        place(player, ModContent.FAX_MACHINE, at.offset(3, 0, 1));
        place(player, ModContent.BACKBONE_TERMINAL, at.offset(3, 0, -1));
        place(player, ModContent.COPPER_CABLE, at.offset(4, 0, 0));
        place(player, ModContent.RADIO_TOWER, at.offset(4, 0, -1));
        place(player, ModContent.TOWER_MAST, at.offset(4, 1, -1));
        place(player, ModContent.TOWER_MAST, at.offset(4, 2, -1));
        place(player, ModContent.LOCKER, at.offset(4, 0, 1));
        place(player, ModContent.SERVER_RACK, at.offset(5, 0, 0));
        place(player, ModContent.CABLE_TAP, at.offset(-1, 0, -1));
        place(player, ModContent.NETWORK_RELAY, at.offset(1, 0, 1));
        // With nothing connected: what a player sees right after setting one down.
        place(player, ModContent.NETWORK_INTERFACE, at.offset(-3, 0, -5));
        place(player, ModContent.BACKBONE_TERMINAL, at.offset(0, 0, -5));
        place(player, ModContent.SERVER_RACK, at.offset(3, 0, -5));
        place(player, ModContent.ROUTER, at.offset(6, 0, -5));
        place(player, ModContent.NETWORK_SWITCH, at.offset(-6, 0, -5));
        level.setBlock(at.offset(6, 0, 1), ModContent.PHONE.defaultBlockState()
                .setValue(dev.trunkline.mod.block.PhoneBlock.WALL, true)
                .setValue(dev.trunkline.mod.block.PhoneBlock.FACING, Direction.SOUTH), Block.UPDATE_ALL);
        ModContent.PHONE.setPlacedBy(level, at.offset(6, 0, 1), level.getBlockState(at.offset(6, 0, 1)), player,
                new net.minecraft.world.item.ItemStack(ModContent.PHONE));
    }

    private void place(ServerPlayer player, Block block, BlockPos pos) {
        var level = player.serverLevel();
        var item = new net.minecraft.world.item.ItemStack(block);
        level.setBlock(pos, block.defaultBlockState(), Block.UPDATE_ALL);
        // As if the player had set it down: that is what makes it theirs.
        block.setPlacedBy(level, pos, level.getBlockState(pos), player, item);
    }

    private void plan() {
        // -Dtrunkline.gui.size=756x465@4 pictures another size; its pictures go into a folder of that name.
        var size = System.getProperty("trunkline.gui.size", "427x240@4");
        var parts = size.split("[x@]");
        int width = Integer.parseInt(parts[0]);
        int height = Integer.parseInt(parts[1]);
        int scale = Integer.parseInt(parts[2]);
        if (System.getProperty("trunkline.gui.size") != null) {
            directory = new File(directory, size.replace('@', '-'));
            directory.mkdirs();
        }
        mc().options.guiScale().set(scale);
        mc().options.hideGui = true;
        mc().options.cloudStatus().set(net.minecraft.client.CloudStatus.OFF);
        var window = mc().getWindow();
        double density = (double) window.getWidth() / window.getScreenWidth();
        window.setWindowed((int) Math.round(width * scale / density), (int) Math.round(height * scale / density));
        mc().resizeDisplay();
        base = mc().player.blockPosition().offset(0, 0, 4);
        onServer(this::build);
        var all = List.of(new Device("router", 0, 0), new Device("switch", 2, 0), new Device("access_point", -2, 0),
                new Device("interface", 0, -2), new Device("registry", 2, -1), new Device("phone", 2, 1),
                new Device("fax", 3, 1), new Device("backbone", 3, -1), new Device("tower", 4, -1),
                new Device("locker", 4, 1), new Device("tap", -1, -1), new Device("relay", 1, 1), new Device("rack", 5, 0),
                new Device("interface_alone", -3, -5), new Device("backbone_alone", 0, -5),
                new Device("rack_alone", 3, -5), new Device("router_alone", 6, -5),
                new Device("switch_alone", -6, -5), new Device("wall_phone", 6, 1));
        var only = System.getProperty("trunkline.gui.only", "");
        for (var device : all) {
            if (only.isEmpty() || List.of(only.split(",")).contains(device.name())) devices.add(device);
        }
        steps.add(() -> wait = 60);
        // Approval on the switch, then something new beside it, which has to wait.
        steps.add(() -> {
            onServer(player -> {
                var service = dev.trunkline.mod.net.NetworkService.current();
                service.engine().setApproval(dev.trunkline.mod.net.Positions.node(player.level(), base.offset(2, 0, 0)),
                        true);
                place(player, ModContent.PHONE, base.offset(2, 0, -2));
                place(player, ModContent.COPPER_CABLE, base.offset(2, 1, 0));
                place(player, ModContent.PHONE, base.offset(2, 1, 1));
            });
            wait = 60;
        });
        for (var device : devices) visit(device);
        managed(only);
        steps.add(() -> {
            LOG.info("GUI SHOTS DONE");
            mc().stop();
        });
    }

    /**
     * A managed router in a house, pictured as whoever has no password, as the customer and as the provider:
     * {@code -Dtrunkline.gui.only=managed_locked,managed_home,managed_provider}.
     */
    private void managed(String only) {
        var home = new Device("managed", 12, 1);
        var wanted = List.of("managed_locked", "managed_home", "managed_provider").stream()
                .filter(name -> only.isEmpty() || List.of(only.split(",")).contains(name)).toList();
        if (wanted.isEmpty()) return;
        steps.add(() -> {
            onServer(player -> {
                var service = dev.trunkline.mod.net.NetworkService.current();
                place(player, ModContent.ROUTER, base.offset(10, 0, 0));
                service.changeSettings(node(player, 10, 0),
                        java.util.Map.of(dev.trunkline.mod.block.DeviceSettings.ROLE, "access"));
                place(player, ModContent.COPPER_CABLE, base.offset(11, 0, 0));
                place(player, ModContent.COPPER_CABLE, base.offset(12, 0, 0));
                place(player, ModContent.ROUTER, base.offset(12, 0, 1));
                place(player, ModContent.COPPER_CABLE, base.offset(12, 0, 2));
                place(player, ModContent.NETWORK_INTERFACE, base.offset(12, 0, 3));
                dev.trunkline.mod.net.Managed.set(service, node(player, 12, 1), true, "guest");
                service.engine().setDevicePassword(node(player, 12, 1),
                        "provider".getBytes(java.nio.charset.StandardCharsets.UTF_8));
            });
            wait = 60;
        });
        for (var name : wanted) {
            steps.add(() -> onServer(player -> {
                var service = dev.trunkline.mod.net.NetworkService.current();
                var node = node(player, 12, 1);
                dev.trunkline.mod.gui.Access.lockNow(service, player, node);
                if (name.equals("managed_home")) dev.trunkline.mod.gui.Unlocks.setHomeBy(service, player, node);
                if (name.equals("managed_provider")) dev.trunkline.mod.gui.Unlocks.setBy(service, player, node);
            }));
            visit(new Device(name, home.x(), home.z()));
        }
    }

    private dev.trunkline.core.graph.NodePos node(ServerPlayer player, int x, int z) {
        return dev.trunkline.mod.net.Positions.node(player.level(), base.offset(x, 0, z));
    }

    private void visit(Device device) {
        steps.add(() -> {
            var pos = base.offset(device.x(), 0, device.z());
            mc().setScreen(null);
            onServer(player -> {
                player.getAbilities().flying = true;
                player.onUpdateAbilities();
                player.teleportTo(player.serverLevel(), pos.getX() + 0.5, pos.getY() + 1.5, pos.getZ() + 2.5, 180, 35);
                player.getInventory().clearContent();
            });
            wait = 15;
        });
        steps.add(() -> {
            var pos = base.offset(device.x(), 0, device.z());
            mc().gameMode.useItemOn(mc().player, InteractionHand.MAIN_HAND,
                    new BlockHitResult(pos.getCenter(), Direction.SOUTH, pos, false));
            wait = 30;
        });
        steps.add(() -> {
            var screen = mc().screen;
            // The pointer out of the way, so that no tip lies over the picture.
            dev.trunkline.shots.tour.Reflect.set(mc().mouseHandler, "xpos", 0.0);
            dev.trunkline.shots.tour.Reflect.set(mc().mouseHandler, "ypos", 0.0);
            if (screen == null) {
                LOG.warn("No screen for {}", device.name());
                return;
            }
            var pages = new ArrayList<String>();
            if (screen instanceof KitScreen kit) {
                for (var nav : dev.trunkline.shots.tour.Reflect.<List<KitScreen.Nav>>call(kit, "pages")) {
                    pages.add(nav.id());
                }
            }
            var queue = new ArrayDeque<Runnable>();
            if (pages.isEmpty()) {
                queue.add(() -> save(device.name()));
            }
            if (screen instanceof dev.trunkline.client.fax.FaxScreen fax) {
                for (var tab : List.of("setup", "facts")) {
                    queue.add(() -> {
                        fax.show(tab);
                        wait = 25;
                    });
                    queue.add(() -> save(device.name() + "-" + tab));
                }
                queue.add(() -> {
                    press("facts-tabs", GLFW.GLFW_KEY_RIGHT);
                    wait = 10;
                });
                queue.add(() -> save(device.name() + "-facts-lights"));
                queue.add(() -> {
                    fax.show("setup");
                    wait = 15;
                });
                queue.add(() -> {
                    press("device-name", GLFW.GLFW_KEY_ENTER);
                    wait = 25;
                });
                queue.add(() -> save("name-dialog-" + device.name()));
            }
            if (screen instanceof dev.trunkline.client.phone.DeskPhoneScreen) {
                for (var tab : List.of("setup", "facts")) {
                    queue.add(() -> {
                        press("tab-" + tab, GLFW.GLFW_KEY_ENTER);
                        wait = 25;
                    });
                    queue.add(() -> save(device.name() + "-" + tab));
                }
                queue.add(() -> {
                    press("facts-tabs", GLFW.GLFW_KEY_RIGHT);
                    wait = 10;
                });
                queue.add(() -> save(device.name() + "-facts-lights"));
                queue.add(() -> {
                    press("tab-setup", GLFW.GLFW_KEY_ENTER);
                    wait = 15;
                });
                queue.add(() -> {
                    press("device-name", GLFW.GLFW_KEY_ENTER);
                    wait = 25;
                });
                queue.add(() -> save("name-dialog-" + device.name()));
            }
            for (var page : pages) {
                queue.add(() -> {
                    // The pointer out of the way, so that no tip lies over the picture.
                    dev.trunkline.shots.tour.Reflect.set(mc().mouseHandler, "xpos", 0.0);
                    dev.trunkline.shots.tour.Reflect.set(mc().mouseHandler, "ypos", 0.0);
                    ((KitScreen) screen).show(page);
                    wait = 25;
                });
                queue.add(() -> save(device.name() + "-" + page));
                if (page.equals("facts")) {
                    queue.add(() -> {
                        if (((KitScreen) screen).find("facts-tabs") instanceof dev.trunkline.client.ui.Tabs tabs) {
                            tabs.onKeyPress(GLFW.GLFW_KEY_RIGHT, 0, 0);
                        }
                        wait = 10;
                    });
                    queue.add(() -> save(device.name() + "-facts-lights"));
                }
            }
            if (device.name().equals("router")) dialogs(queue, (KitScreen) screen);
            // The dialogs behind the name card's button and the two pencils.
            if (device.name().equals("rack")) named(queue, "advanced", "device-name", "name-dialog-rack");
            if (device.name().equals("switch")) named(queue, "settings", "rename", "name-dialog-switch");
            var rest = new ArrayList<>(steps);
            steps.clear();
            steps.addAll(queue);
            steps.addAll(rest);
        });
    }

    /** The router's two dialogs in parts: a port's four and a new plan's two. */
    private void dialogs(ArrayDeque<Runnable> queue, KitScreen kit) {
        for (var dialog : List.of(List.of("ports", "edit-port-2", "4"), List.of("customers", "add-customer", "2"))) {
            queue.add(() -> {
                kit.show(dialog.get(0));
                wait = 15;
            });
            queue.add(() -> {
                if (kit.find(dialog.get(1)) instanceof dev.trunkline.client.ui.Widget button) {
                    button.onKeyPress(GLFW.GLFW_KEY_ENTER, 0, 0);
                } else {
                    LOG.warn("Nothing to press: {}", dialog.get(1));
                }
                wait = 25;
            });
            for (int part = 1; part <= Integer.parseInt(dialog.get(2)); part++) {
                int number = part;
                queue.add(() -> save("router-dialog-" + dialog.get(0) + "-" + number));
                queue.add(() -> {
                    if (kit.find("dialog-tabs") instanceof dev.trunkline.client.ui.Tabs tabs) {
                        tabs.onKeyPress(GLFW.GLFW_KEY_RIGHT, 0, 0);
                    }
                    wait = 15;
                });
            }
            queue.add(() -> {
                kit.keyPressed(GLFW.GLFW_KEY_ESCAPE, 0, 0);
                wait = 10;
            });
        }
    }

    private void named(ArrayDeque<Runnable> queue, String page, String button, String picture) {
        queue.add(() -> {
            ((KitScreen) mc().screen).show(page);
            wait = 15;
        });
        queue.add(() -> {
            if (((KitScreen) mc().screen).find(button) instanceof dev.trunkline.client.ui.Widget widget) {
                widget.onKeyPress(GLFW.GLFW_KEY_ENTER, 0, 0);
            } else {
                LOG.warn("Nothing to press: {}", button);
            }
            wait = 25;
        });
        queue.add(() -> save(picture));
        queue.add(() -> {
            mc().screen.keyPressed(GLFW.GLFW_KEY_ESCAPE, 0, 0);
            wait = 10;
        });
    }

    private static void press(String id, int key) {
        if (mc().screen instanceof io.wispforest.owo.ui.base.BaseOwoScreen<?> || mc().screen != null) {
            for (var child : mc().screen.children()) {
                if (child instanceof io.wispforest.owo.ui.core.OwoUIAdapter<?> adapter
                        && adapter.rootComponent.childById(io.wispforest.owo.ui.core.Component.class, id)
                                instanceof io.wispforest.owo.ui.core.Component found) {
                    found.onKeyPress(key, 0, 0);
                    return;
                }
            }
        }
        LOG.warn("Nothing to press: {}", id);
    }

    private void save(String name) {
        var file = new File(directory, name + ".png");
        try (var image = Screenshot.takeScreenshot(mc().getMainRenderTarget())) {
            image.writeToFile(file);
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
        LOG.info("pictured {}", name);
    }
}
