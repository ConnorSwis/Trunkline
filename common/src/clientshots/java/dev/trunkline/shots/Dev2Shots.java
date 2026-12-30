package dev.trunkline.shots;

import dev.trunkline.client.phone.CellScreen;
import dev.trunkline.mod.ModContent;
import dev.trunkline.mod.cell.CellphoneItem;
import dev.trunkline.mod.cell.SimCardItem;
import dev.trunkline.mod.locker.LockerBlockEntity;
import dev.trunkline.mod.locker.LockerData;
import dev.trunkline.mod.net.NetworkService;
import dev.trunkline.mod.net.Positions;
import io.wispforest.owo.ui.base.BaseOwoScreen;
import io.wispforest.owo.ui.core.Component;
import io.wispforest.owo.ui.core.OwoUIAdapter;
import io.wispforest.owo.ui.core.ParentComponent;
import java.io.File;
import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.client.renderer.blockentity.ChestRenderer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.glfw.GLFW;

/**
 * Development tool, never shipped. With {@code -Dtrunkline.dev2=DIR} it plays through what build 0.2.0-dev.2 added,
 * as a player would: a SIM card written in a disk drive by the program {@code sim}, put into phones, the locker at
 * its keypad, as its owner and from a program, and the screens at several sizes.
 */
public final class Dev2Shots extends CellTests {
    private static final String WIFI_KEY = "harbour-7";
    /** name, window pixels, GUI scale. */
    private static final String[][] ALL = { { "scale1", "1280", "720", "1" }, { "scale2", "1280", "720", "2" },
            { "scale3", "1280", "720", "3" }, { "scale4", "1920", "1080", "4" }, { "small", "854", "480", "2" },
            { "320x240", "1280", "960", "4" } };
    private static final String[] NORMAL = { "scale3", "1280", "720", "3" };

    private BlockPos drive;
    private BlockPos locker;
    private BlockPos programs;
    private String key;
    private String lockerAddress;
    private String number;

    @Override
    void install() {
        var target = System.getProperty("trunkline.dev2");
        if (target == null) return;
        directory = new File(target);
        directory.mkdirs();
        Harness.onTick(this::tick);
    }

    // ---- helpers ----

    /** From 24 to 26 December chests are drawn as presents; the pictures show the everyday chest. */
    private static void plainChests() {
        var renderer = mc().getBlockEntityRenderDispatcher()
                .getRenderer(new ChestBlockEntity(BlockPos.ZERO, Blocks.CHEST.defaultBlockState()));
        try {
            Field field = ChestRenderer.class.getDeclaredField("xmasTextures");
            field.setAccessible(true);
            field.setBoolean(renderer, false);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Object field(Object target, Class<?> owner, String name) {
        try {
            var field = owner.getDeclaredField(name);
            field.setAccessible(true);
            return field.get(target);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    /** A component of whatever owo screen is open. */
    private static Component part(String id) {
        if (mc().screen instanceof CellScreen phone) return phone.find(id);
        if (!(mc().screen instanceof BaseOwoScreen<?> screen)) return null;
        var adapter = (OwoUIAdapter<?>) field(screen, BaseOwoScreen.class, "uiAdapter");
        return adapter == null ? null : ((ParentComponent) adapter.rootComponent).childById(Component.class, id);
    }

    private void tap(String id) {
        await(id, 200, () -> part(id) != null);
        click(id);
    }

    /** The CellTests click looks on phone screens only: this one looks on every owo screen. */
    @Override
    void click(String id) {
        if (!(mc().screen instanceof BaseOwoScreen<?>) || mc().screen instanceof CellScreen) {
            then(1, "wait for " + id, () -> {
            });
        }
        await(id, 200, () -> part(id) != null);
        then(2, "scroll to " + id, () -> {
            var target = part(id);
            for (var parent = target.parent(); parent != null; parent = parent.parent()) {
                if (parent instanceof io.wispforest.owo.ui.container.ScrollContainer<?> area) {
                    if (target.y() < area.y() || target.y() + target.height() > area.y() + area.height()) {
                        area.scrollTo(target);
                    }
                    break;
                }
            }
        });
        then(8, "click " + id, () -> {
            var target = part(id);
            if (target == null) {
                check(false, "not on screen: " + id);
                return;
            }
            point(target.x() + target.width() * 0.5, target.y() + target.height() * 0.5);
            mouse(GLFW.GLFW_PRESS);
            mouse(GLFW.GLFW_RELEASE);
        });
    }

    private void at(String[] size) {
        resize(size);
    }

    private void sizes(String name) {
        for (var size : ALL) {
            at(size);
            picture(name + "-" + size[0]);
        }
        at(NORMAL);
    }

    private ServerPlayer me() {
        return mc().getSingleplayerServer().getPlayerList().getPlayer(mc().player.getUUID());
    }

    private <T> T get(java.util.function.Function<ServerPlayer, T> what) {
        return onServer(() -> what.apply(me()));
    }

    private void look(ServerPlayer player, double x, double y, double z, Vec3 target) {
        var eye = new Vec3(x, y + player.getEyeHeight(), z);
        var to = target.subtract(eye);
        float yaw = (float) Math.toDegrees(Math.atan2(-to.x, to.z));
        float pitch = (float) -Math.toDegrees(Math.atan2(to.y, Math.sqrt(to.x * to.x + to.z * to.z)));
        player.teleportTo(player.serverLevel(), x, y, z, yaw, pitch);
    }

    /** Stands north of a block and looks at it. */
    private void facing(Supplier<BlockPos> where) {
        onPlayer(2, "stand at a block", player -> {
            var pos = where.get();
            look(player, pos.getX() + 0.5, base.getY(), pos.getZ() - 1.6, Vec3.atCenterOf(pos));
        });
    }

    /** A right click on a block with whatever is in the main hand, as the client sends it. */
    private void useOn(Supplier<BlockPos> where, Direction face) {
        then(10, "use a block", () -> mc().gameMode.useItemOn(mc().player, InteractionHand.MAIN_HAND,
                new BlockHitResult(Vec3.atCenterOf(where.get()).relative(face, 0.5), face, where.get(), false)));
    }

    private void closeScreen() {
        press(GLFW.GLFW_KEY_ESCAPE);
        then(10, "closed", () -> {
        });
    }

    private void hold(Supplier<ItemStack> main, Supplier<ItemStack> off) {
        onPlayer(5, "hold", player -> {
            player.getInventory().selected = 0;
            player.getInventory().setItem(0, main.get());
            player.getInventory().offhand.set(0, off.get());
            player.connection.send(new net.minecraft.network.protocol.game.ClientboundSetCarriedItemPacket(0));
        });
        then(5, "slot 1", () -> mc().player.getInventory().selected = 0);
    }

    /** The first stack of this item in the player's inventory, or empty. */
    private static ItemStack find(ServerPlayer player, net.minecraft.world.item.Item item,
            java.util.function.Predicate<ItemStack> more) {
        var inventory = player.getInventory();
        for (int i = 0; i < inventory.getContainerSize(); i++) {
            var stack = inventory.getItem(i);
            if (stack.is(item) && more.test(stack)) return stack;
        }
        return ItemStack.EMPTY;
    }

    private ItemStack written(ServerPlayer player, String wanted) {
        return find(player, ModContent.SIM_CARD, s -> s.get(SimCardItem.LABEL) != null
                && s.get(SimCardItem.LABEL).number().equals(wanted));
    }

    // ---- container screens ----

    private static int[] slotAt(int index) {
        var screen = (AbstractContainerScreen<?>) mc().screen;
        var slot = screen.getMenu().slots.get(index);
        int left = (int) field(screen, AbstractContainerScreen.class, "leftPos");
        int top = (int) field(screen, AbstractContainerScreen.class, "topPos");
        return new int[] { left + slot.x + 8, top + slot.y + 8 };
    }

    private static int slotOf(java.util.function.Predicate<ItemStack> wanted) {
        var slots = ((AbstractContainerScreen<?>) mc().screen).getMenu().slots;
        for (var slot : slots) {
            if (wanted.test(slot.getItem())) return slot.index;
        }
        return -1;
    }

    private void onSlot(Supplier<Integer> index, int button, ClickType type, String what) {
        then(8, what, () -> {
            var menu = ((AbstractContainerScreen<?>) mc().screen).getMenu();
            int slot = index.get();
            if (slot < 0) {
                check(false, "no slot for: " + what);
                return;
            }
            mc().gameMode.handleInventoryMouseClick(menu.containerId, slot, button, type, mc().player);
        });
    }

    private void hover(Supplier<Integer> index) {
        then(5, "hover", () -> {
            var at = slotAt(index.get());
            point(at[0], at[1]);
        });
    }

    private void containerUp() {
        await("a container screen", () -> mc().screen instanceof AbstractContainerScreen<?>);
    }

    private boolean gone(BlockPos pos) {
        return onServer(() -> mc().getSingleplayerServer().overworld().getBlockState(pos).isAir());
    }

    /** Holds the left button on a block for so many ticks, as a player who mines it. */
    private void mine(Supplier<BlockPos> where, int ticks) {
        then(5, "start mining", () -> mc().gameMode.startDestroyBlock(where.get(), Direction.NORTH));
        for (int i = 0; i < ticks; i++) {
            then(1, "mining", () -> {
                if (mc().level.getBlockState(where.get()).isAir()) return;
                mc().gameMode.continueDestroyBlock(where.get(), Direction.NORTH);
            });
        }
        then(5, "let go", () -> mc().gameMode.stopDestroyBlock());
    }

    // ---- the computer's terminal ----

    private void openComputer(Supplier<BlockPos> pos) {
        facing(pos);
        hold(() -> ItemStack.EMPTY, () -> ItemStack.EMPTY);
        useOn(pos, Direction.NORTH);
        await("the computer", () -> mc().screen instanceof AbstractContainerScreen<?>);
        then(20, "its terminal", () -> {
        });
    }

    private void line(String text) {
        if (!text.isEmpty()) type(text);
        press(GLFW.GLFW_KEY_ENTER);
        then(16, "the answer", () -> {
        });
    }

    private void still(String name) {
        then(10, "shot " + name, () -> shot(name));
    }

    // ---- the scene ----

    private void scene(ServerPlayer player) {
        base = player.blockPosition();
        for (var rule : List.of("gamerule doDaylightCycle false", "gamerule doWeatherCycle false",
                "gamerule doMobSpawning false", "gamerule sendCommandFeedback false", "time set 6000",
                "weather clear")) {
            player.server.getCommands().performPrefixedCommand(player.server.createCommandSourceStack(), rule);
        }
        var router = base.offset(0, 0, 4);
        place(player, router, ModContent.ROUTER);
        accessPoint = router.offset(-1, 0, 0);
        place(player, accessPoint, ModContent.ACCESS_POINT);
        place(player, router.offset(1, 0, 0), ModContent.COPPER_CABLE);
        place(player, router.offset(1, 1, 0), ModContent.REGISTRY_NODE);
        place(player, router.offset(2, 0, 0), ModContent.NETWORK_INTERFACE);
        computer = router.offset(3, 0, 0);
        drive = computer.offset(1, 0, 0);
        place(player, router.offset(0, 0, -1), ModContent.COPPER_CABLE);
        locker = router.offset(1, 0, -1);
        place(player, locker, ModContent.LOCKER);
        place(player, router.offset(0, 0, 1), ModContent.COPPER_CABLE);
        place(player, router.offset(0, 0, 2), ModContent.REGISTRY_NODE);
        place(player, router.offset(1, 0, 1), ModContent.NETWORK_INTERFACE);
        programs = router.offset(1, 0, 2);
        player.serverLevel().setBlockAndUpdate(drive, BuiltInRegistries.BLOCK
                .get(ResourceLocation.fromNamespaceAndPath("computercraft", "disk_drive")).defaultBlockState());
        startComputer(player, computer, """
                local address
                repeat
                  sleep(0.5)
                  local eth = trunkline.interfaces().eth0
                  address = eth and eth.address
                until address
                shell.run("webd", "init")
                shell.run("domain", "register", "town.craft")
                shell.run("domain", "set", "town.craft", "@", "A", address)
                shell.run("pbxd", "init", "town.craft", "--signup", "on", "--cert", "on")
                shell.run("domain", "set", "town.craft", "mail", "A", address)
                shell.run("domain", "set", "town.craft", "@", "MX", "mail")
                shell.run("maild", "init", "town.craft")
                shell.openTab("webd")
                shell.openTab("pbxd")
                shell.openTab("maild")
                term.clear()
                term.setCursorPos(1, 1)
                os.setComputerLabel("ready " .. address)
                """);
    }

    private String labelOf(BlockPos pos) {
        return onServer(() -> {
            var level = mc().getSingleplayerServer().overworld();
            return level.getBlockEntity(pos).saveWithoutMetadata(level.registryAccess()).getString("Label");
        });
    }

    private LockerBlockEntity box() {
        return (LockerBlockEntity) mc().getSingleplayerServer().overworld().getBlockEntity(locker);
    }

    private LockerData.Entry entry() {
        return box().entry();
    }

    private void owner(UUID id) {
        onPlayer(5, "owner", player -> {
            var owner = id == null ? player.getUUID() : id;
            // Another owner on the record too: a locker whose record has somebody else's name starts blank.
            dev.trunkline.shots.tour.Reflect.set(box().entry(), "owner", owner);
            box().setOwner(owner);
            // The network keeps its own note of the owner; placing is what replaces it.
            NetworkService.current().blockPlaced(player.serverLevel(), locker,
                    (dev.trunkline.mod.block.NetworkBlock) box().getBlockState().getBlock(), owner);
            var state = box().getBlockState();
            box().getLevel().sendBlockUpdated(locker, state, state, 3);
        });
    }

    // ---- the script ----

    @Override
    void script() {
        at(NORMAL);
        then(20, "plain chests", Dev2Shots::plainChests);
        onPlayer(40, "build", this::scene);
        onPlayer(5, "survival", player -> player.setGameMode(GameType.SURVIVAL));
        await("the server computer", 2400, () -> {
            var label = labelOf(computer);
            return label.startsWith("ready ");
        });
        then(1, "carrier", () -> {
            server = labelOf(computer).replace("ready ", "");
            setting(accessPoint, Map.of("ssid", "Town", "key", WIFI_KEY, "carrier", server, "range", "32"));
        });
        var only = System.getProperty("trunkline.dev2.only", "sim,locker");
        if (only.contains("sim")) sim();
        if (only.contains("locker")) lockers();
        finish();
    }

    // ---- SIM ----

    private void sim() {
        // The card goes into the drive by a player's own shift-click.
        facing(() -> drive);
        hold(() -> new ItemStack(ModContent.SIM_CARD), () -> ItemStack.EMPTY);
        then(5, "blank name", () -> check(mc().player.getMainHandItem().getHoverName().getString().equals("Blank SIM"),
                "an unwritten card is called Blank SIM: " + mc().player.getMainHandItem().getHoverName().getString()));
        onPlayer(5, "empty hand to open the drive", player -> {
            player.getInventory().setItem(9, player.getInventory().getItem(0));
            player.getInventory().setItem(0, ItemStack.EMPTY);
        });
        useOn(() -> drive, Direction.NORTH);
        containerUp();
        onSlot(() -> slotOf(s -> s.is(ModContent.SIM_CARD)), 0, ClickType.QUICK_MOVE, "shift-click the card in");
        expect("the disk drive takes a SIM card", () -> onServer(() -> {
            var container = (Container) mc().getSingleplayerServer().overworld().getBlockEntity(drive);
            return container.getItem(0).is(ModContent.SIM_CARD);
        }));
        picture("sim-drive-blank");
        closeScreen();

        openComputer(() -> computer);
        line("sim");
        then(20, "asking", () -> {
        });
        still("sim-wizard-start");
        line("");
        line("Alice");
        line("Town");
        line(WIFI_KEY);
        still("sim-wizard-wifi");
        line("");
        line("");
        line("alice");
        line("https://town.craft");
        line("Shop");
        line("100");
        line("");
        still("sim-wizard-summary");
        line("y");
        then(60, "written", () -> {
        });
        still("sim-wizard-ready");
        line("clear");
        line("sim read");
        still("sim-read");
        closeScreen();
        expect("the card in the drive is written", () -> onServer(() -> {
            var container = (Container) mc().getSingleplayerServer().overworld().getBlockEntity(drive);
            var label = container.getItem(0).get(SimCardItem.LABEL);
            if (label == null) return false;
            number = label.number();
            return label.name().equals("Alice");
        }));
        facing(() -> drive);
        useOn(() -> drive, Direction.NORTH);
        containerUp();
        hover(() -> slotOf(s -> s.is(ModContent.SIM_CARD)));
        still("sim-drive-written");
        onSlot(() -> slotOf(s -> s.is(ModContent.SIM_CARD)), 0, ClickType.QUICK_MOVE, "take the card");
        closeScreen();

        // How it looks: in the hand, on the ground beside a phone, in the inventory.
        onPlayer(10, "an open place", player -> {
            var card = written(player, number).copy();
            check(!card.isEmpty(), "the written card is in the player's inventory");
            player.getInventory().clearContent();
            player.getInventory().setItem(0, card);
            player.getInventory().setItem(1, new ItemStack(ModContent.CELLPHONE));
            look(player, base.getX() + 0.5, base.getY(), base.getZ() - 6, Vec3.atCenterOf(base.offset(0, 1, -2)));
        });
        then(30, "the hand", () -> mc().player.getInventory().selected = 0);
        still("sim-in-hand");
        then(5, "phone", () -> mc().player.getInventory().selected = 1);
        then(20, "the phone in hand", () -> {
        });
        still("phone-in-hand");
        then(5, "card again", () -> {
            mc().player.getInventory().selected = 0;
            mc().options.setCameraType(CameraType.THIRD_PERSON_FRONT);
        });
        then(30, "third person", () -> {
        });
        still("sim-third-person");
        then(5, "first person", () -> {
            mc().options.setCameraType(CameraType.FIRST_PERSON);
            mc().player.getInventory().selected = 8;
        });
        onPlayer(5, "drop both", player -> {
            double x = base.getX() + 0.5, y = base.getY() + 0.1, z = base.getZ() - 6;
            look(player, x, base.getY(), z - 1.3, new Vec3(x, base.getY(), z));
            for (var drop : List.of(new ItemEntity(player.serverLevel(), x + 0.35, y, z,
                    player.getInventory().getItem(0).copy(), 0, 0, 0),
                    new ItemEntity(player.serverLevel(), x - 0.35, y, z, new ItemStack(ModContent.CELLPHONE), 0, 0,
                            0))) {
                drop.setNeverPickUp();
                drop.addTag("dev2");
                player.serverLevel().addFreshEntity(drop);
            }
        });
        then(60, "they lie", () -> mc().options.hideGui = true);
        still("sim-on-ground");
        then(30, "turned", () -> {
        });
        still("sim-on-ground-turned");
        onPlayer(20, "clear the ground", player -> player.server.getCommands()
                .performPrefixedCommand(player.server.createCommandSourceStack(), "kill @e[tag=dev2]"));
        then(5, "gui back", () -> mc().options.hideGui = false);

        then(10, "inventory", () -> mc().setScreen(new InventoryScreen(mc().player)));
        containerUp();
        hover(() -> slotOf(s -> s.is(ModContent.SIM_CARD)));
        still("sim-inventory-tooltip");
        onSlot(() -> slotOf(s -> s.is(ModContent.SIM_CARD)), 0, ClickType.PICKUP, "pick up the card");
        hover(() -> slotOf(s -> s.is(ModContent.CELLPHONE)));
        still("sim-on-cursor");
        onSlot(() -> slotOf(s -> s.is(ModContent.CELLPHONE)), 1, ClickType.PICKUP, "right-click the phone");
        expect("right-clicking the phone with the card puts it in", () -> get(p -> {
            var phone = find(p, ModContent.CELLPHONE, s -> true);
            return phone.get(SimCardItem.SIM) != null && written(p, number).isEmpty()
                    && p.containerMenu.getCarried().isEmpty();
        }));
        then(20, "the message", () -> {
        });
        still("sim-put-in-inventory");
        closeScreen();
        still("sim-put-in-chat");
        hold(() -> {
            var phone = find(me(), ModContent.CELLPHONE, s -> true).copy();
            me().getInventory().clearContent();
            return phone;
        }, () -> ItemStack.EMPTY);
        then(10, "open the phone", () -> mc().gameMode.useItem(mc().player, InteractionHand.MAIN_HAND));
        await("the phone", () -> mc().screen instanceof CellScreen);
        then(5, "id", () -> mine = UUID.fromString(((CellScreen) mc().screen).view().phone()));
        expect("it shows the Hello page", () -> part("sim-hello") != null);
        expect("it joins and registers by itself", () -> state().online() && number.equals(state().number())
                && state().registered());
        then(60, "settled", () -> {
        });
        sizes("sim-hello");
        click("sim-done");
        page("home");
        picture("phone-home");
        click("app-mail");
        then(60, "the mailbox", () -> {
        });
        picture("sim-mail-app");
        click("nav-home");
        at(ALL[5]);
        picture("phone-home-320x240");
        at(NORMAL);

        onPlayer(5, "Bob joins", this::join);
        await("Bob's phone", () -> onServer(() -> !cells().phonesOf(bob).isEmpty()));
        then(5, "Bob connects", () -> onServer(() -> {
            theirs = cells().phonesOf(bob).getFirst();
            cells().join(bob, theirs, "Town", WIFI_KEY);
            return null;
        }));
        await("Bob online", () -> bobState().online());
        then(5, "Bob signs up", () -> onServer(() -> {
            cells().signUp(bob, theirs, "town.craft", "Bob");
            return null;
        }));
        await("Bob's number", () -> bobState().number() != null && bobState().registered());
        then(20, "Bob calls the card's number", () -> onServer(() -> cells().dial(bob, theirs, number)));
        page("call");
        await("ringing", 1200, () -> ((CellScreen) mc().screen).view().call().state().equals("ringing_in"));
        check(true, "the number on the card rings");
        picture("sim-ringing");
        click("answer");
        expect("answered", () -> ((CellScreen) mc().screen).view().call().state().equals("active"));
        click("hangup");
        then(20, "over", () -> {
        });

        // Take it out on the settings page.
        click("nav-home");
        click("app-settings");
        page("settings");
        click("set-sim");
        page("sim");
        picture("sim-settings");
        click("sim-eject");
        picture("sim-eject-confirm");
        click("sheet-yes");
        expect("Take out gives the card back and the number goes with it",
                () -> !get(p -> written(p, number)).isEmpty() && state().number() == null);
        picture("sim-taken-out");
        closeScreen();

        // The same card in a second phone, by hand.
        var carried = new ItemStack[1];
        onPlayer(5, "keep the card aside", player -> {
            carried[0] = written(player, number).copy();
            player.getInventory().clearContent();
        });
        hold(() -> new ItemStack(ModContent.CELLPHONE), () -> carried[0]);
        then(10, "use the phone, card in the other hand",
                () -> mc().gameMode.useItem(mc().player, InteractionHand.MAIN_HAND));
        await("the phone", () -> mc().screen instanceof CellScreen);
        then(5, "id", () -> {
            var second = UUID.fromString(((CellScreen) mc().screen).view().phone());
            check(!second.equals(mine), "this is another phone");
            mine = second;
        });
        expect("the second phone says Hello and has the number", () -> part("sim-hello") != null
                && state().online() && number.equals(state().number()) && state().registered());
        then(40, "settled", () -> {
        });
        picture("sim-second-phone");
        click("sim-done");
        closeScreen();

        // A card without a name, written in one line.
        onPlayer(5, "a blank card in the drive", player -> {
            var container = (Container) player.serverLevel().getBlockEntity(drive);
            container.setItem(0, new ItemStack(ModContent.SIM_CARD));
            container.setChanged();
        });
        openComputer(() -> computer);
        line("clear");
        line("sim write 260 --wifi Town");
        then(60, "written", () -> {
        });
        still("sim-write-one-line");
        line("sim erase");
        still("sim-erase");
        line("sim write 261 --wifi Town");
        then(60, "written", () -> {
        });
        closeScreen();
        onPlayer(5, "a new phone and the card", player -> {
            var container = (Container) player.serverLevel().getBlockEntity(drive);
            var card = container.getItem(0).copy();
            container.setItem(0, ItemStack.EMPTY);
            player.getInventory().clearContent();
            player.getInventory().setItem(0, card);
        });
        hold(() -> {
            var card = me().getInventory().getItem(0).copy();
            return card;
        }, () -> new ItemStack(ModContent.CELLPHONE));
        then(10, "use the card, phone in the other hand",
                () -> mc().gameMode.useItem(mc().player, InteractionHand.MAIN_HAND));
        await("the phone", () -> mc().screen instanceof CellScreen);
        then(5, "id", () -> mine = UUID.fromString(((CellScreen) mc().screen).view().phone()));
        expect("a card without a name sets up too", () -> part("sim-hello") != null && "261".equals(state().number()));
        then(40, "settled", () -> {
        });
        sizes("sim-hello-noname");
        click("sim-done");
        closeScreen();
    }

    // ---- the locker ----

    private void lockers() {
        onPlayer(5, "things to store", player -> {
            player.getInventory().clearContent();
            player.getInventory().setItem(9, new ItemStack(Items.EMERALD, 32));
            player.getInventory().setItem(10, new ItemStack(Items.DIAMOND, 5));
            player.getInventory().setItem(11, new ItemStack(Items.CHEST, 3));
        });
        facing(() -> locker);
        hold(() -> ItemStack.EMPTY, () -> ItemStack.EMPTY);
        then(20, "looking at it", () -> {
        });
        still("locker-block");
        useOn(() -> locker, Direction.NORTH);
        await("the keypad", () -> part("owner-page") != null);
        click("owner-page");
        await("the owner's screen", () -> part("slot-1") != null);
        sizes("locker-slots");
        click("slot-1");
        containerUp();
        onSlot(() -> slotOf(s -> s.is(Items.EMERALD)), 0, ClickType.QUICK_MOVE, "put emeralds in");
        onSlot(() -> slotOf(s -> s.is(Items.CHEST)), 0, ClickType.QUICK_MOVE, "put chests in");
        picture("locker-put-in");
        closeScreen();
        await("the fresh code", () -> part("done") != null);
        sizes("locker-fresh");
        click("change");
        await("the slot page", () -> part("set-code") != null);
        sizes("locker-slot");
        click("code");
        type("1234");
        click("set-code");
        expect("the owner sets a code", () -> onServer(() -> entry().book.code(0).equals("1234")));
        picture("locker-code-set");
        click("code");
        type("12");
        click("set-code");
        then(20, "toast", () -> {
        });
        picture("locker-code-short");
        click("nav-slots");
        await("slots", () -> part("slot-2") != null);
        click("slot-2");
        containerUp();
        onSlot(() -> slotOf(s -> s.is(Items.DIAMOND)), 0, ClickType.QUICK_MOVE, "put diamonds in");
        closeScreen();
        await("the fresh code", () -> part("done") != null);
        click("done");
        await("slots", () -> part("slot-2") != null);
        picture("locker-two-used");
        click("keypad");
        await("the keypad", () -> part("key-1") != null);
        sizes("locker-keypad-owner");
        click("back");
        await("slots", () -> part("slot-2") != null);
        click("nav-network");
        await("the network page", () -> part("show-key") != null);
        picture("locker-network-hidden-key");
        click("show-key");
        await("the key", () -> part("copy-key") != null);
        then(30, "settled", () -> {
        });
        sizes("locker-network");
        then(5, "key", () -> onServer(() -> {
            key = NetworkService.current().lockers().key(box());
            lockerAddress = NetworkService.current().lockers().address(Positions.node(box().getLevel(), locker));
            return null;
        }));
        then(5, "has a key and an address", () -> check(!key.isEmpty() && !lockerAddress.isEmpty(),
                "the locker has an address on the cable and a key"));
        click("nav-password");
        await("the password page", () -> part("set-password") != null);
        write("password", "secret");
        click("set-password");
        await("a password is set", () -> part("remove-password") != null);
        then(30, "settled", () -> {
        });
        sizes("locker-password-set");
        closeScreen();

        owner(UUID.randomUUID());
        // Whoever typed the password keeps the owner's page, so the visitor meets another one.
        then(5, "another password", () -> onServer(() -> {
            entry().setPassword("other".getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return null;
        }));
        useOn(() -> locker, Direction.NORTH);
        await("the keypad with a way to the owner page", () -> part("owner-page") != null);
        sizes("locker-visitor-owner-page");
        closeScreen();
        owner(null);
        then(5, "no password", () -> onServer(() -> {
            entry().setPassword(null);
            return null;
        }));

        // A visitor: the locker is somebody else's.
        owner(UUID.randomUUID());
        onPlayer(5, "a visitor with nothing", player -> player.getInventory().clearContent());
        useOn(() -> locker, Direction.NORTH);
        await("the keypad alone", () -> part("key-1") != null && part("slot-1") == null);
        sizes("locker-visitor");
        type("9999");
        then(20, "wrong", () -> {
        });
        sizes("locker-wrong");
        type("1234");
        containerUp();
        picture("locker-visitor-open");
        onSlot(() -> slotOf(s -> s.is(Items.EMERALD)), 0, ClickType.QUICK_MOVE, "take the emeralds");
        onSlot(() -> slotOf(s -> s.is(Items.EMERALD)), 0, ClickType.QUICK_MOVE, "try to put them back");
        then(10, "nothing goes back", () -> check(get(p -> find(p, Items.EMERALD, s -> true).getCount() == 32),
                "a visitor takes and cannot put back"));
        onSlot(() -> slotOf(s -> s.is(Items.CHEST)), 0, ClickType.QUICK_MOVE, "take the chests");
        closeScreen();
        expect("an emptied slot is free", () -> onServer(() -> !entry().book.used(0)));
        facing(() -> locker);
        mine(() -> locker, 320);
        then(10, "still there", () -> check(!gone(locker), "a visitor cannot break it"));
        // Five wrong codes (one already typed above) lock the keypad.
        useOn(() -> locker, Direction.NORTH);
        await("the keypad", () -> part("key-1") != null);
        for (int i = 0; i < 4; i++) {
            type("999" + i);
            then(10, "wrong", () -> {
            });
        }
        then(5, "the right code now", () -> {
        });
        type("0000");
        then(20, "locked", () -> {
        });
        sizes("locker-lockout");
        closeScreen();
        owner(null);

        // Break and place, as the owner does it.
        onPlayer(5, "empty hands", player -> player.getInventory().clearContent());
        facing(() -> locker);
        mine(() -> locker, 320);
        then(10, "gone", () -> check(gone(locker), "the owner breaks it by hand"));
        onPlayer(20, "pick it up", player -> {
            for (var item : player.serverLevel().getEntitiesOfClass(ItemEntity.class,
                    new net.minecraft.world.phys.AABB(locker).inflate(3))) {
                item.setNoPickUpDelay();
                item.teleportTo(player.getX(), player.getY(), player.getZ());
            }
        });
        expect("breaking gives the locker item", () -> get(p ->
                !find(p, ModContent.LOCKER.asItem(), x -> true).isEmpty()));
        then(5, "inventory", () -> mc().setScreen(new InventoryScreen(mc().player)));
        containerUp();
        hover(() -> slotOf(s -> s.is(ModContent.LOCKER.asItem())));
        still("locker-item-tooltip");
        closeScreen();
        hold(() -> {
            var item = find(me(), ModContent.LOCKER.asItem(), s -> true).copy();
            me().getInventory().clearContent();
            return item;
        }, () -> ItemStack.EMPTY);
        facing(() -> locker);
        useOn(() -> locker.below(), Direction.UP);
        expect("placing it again keeps things and codes", () -> onServer(() -> box() != null && entry().book.used(1)
                && !box().contents().empty(1)));
        onPlayer(5, "emeralds for the shop", player -> player.getInventory().clearContent());

        byProgram();
    }

    private void byProgram() {
        onPlayer(5, "a shop computer", player -> startComputer(player, programs, """
                local lockers = require("trunkline.locker")
                repeat sleep(0.5) until trunkline.interfaces().eth0 and trunkline.interfaces().eth0.address
                local l, code, why = lockers.connect("%s", "%s")
                if not l then os.setComputerLabel("E connect " .. tostring(code) .. " " .. tostring(why)) return end
                local slots, code, why = l.slots()
                if not slots then os.setComputerLabel("E slots " .. tostring(code) .. " " .. tostring(why)) return end
                for _, s in ipairs(slots) do
                  print(s.slot, s.used and s.code or "free", s.keep and "kept" or "", #s.items)
                end
                print("set 4:", l.setCode(4, "2468"))
                print("find 2468:", l.find("2468"))
                print("keep 4:", l.keepCode(4, true))
                print("clear 4:", l.clearCode(4))
                print("bad key:", select(2, lockers.connect("%s", "WRONGKEY").slots()))
                os.setComputerLabel("done")
                """.formatted(lockerAddress, key, lockerAddress)));
        await("the program", 2400, () -> {
            var label = labelOf(programs);
            return label.equals("done") || label.startsWith("E ");
        });
        expect("the program finished", () -> {
            var label = labelOf(programs);
            if (!label.equals("done")) org.slf4j.LoggerFactory.getLogger("trunkline-cell").info("program: {}", label);
            return label.equals("done");
        });
        then(5, "it changed the locker", () -> check(onServer(() -> !entry().book.used(3)),
                "the program set, kept and cleared slot 4"));
        openComputer(() -> programs);
        still("locker-by-program");
        closeScreen();
    }
}
