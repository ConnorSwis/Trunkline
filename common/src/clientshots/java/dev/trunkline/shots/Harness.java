package dev.trunkline.shots;

import dev.trunkline.shots.tour.ScreenTour;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.CreativeModeTab;

/**
 * Where the client scripts meet the loader. A loader's harness entry ({@code ShotsFabric},
 * {@code ShotsNeoForge}) calls {@link #start} once and then reports ticks, the start of the client and chat
 * messages; the scripts themselves are the same on both.
 */
public final class Harness {
    /** What the scripts have to ask a loader. */
    public interface Loader {
        /** "page=N current=M" for a creative tab: where the loader's paging put it. */
        String creativePage(CreativeModeInventoryScreen screen, CreativeModeTab tab);
    }

    private static final List<Consumer<Minecraft>> STARTED = new ArrayList<>();
    private static final List<Consumer<Minecraft>> TICKS = new ArrayList<>();
    private static final List<BiConsumer<Component, Boolean>> MESSAGES = new ArrayList<>();
    private static Loader loader;

    private Harness() {
    }

    /** Installs every script; each does nothing unless its system property is set. */
    public static void start(Loader bindings) {
        if (loader != null) throw new IllegalStateException("the client harness was started twice");
        loader = bindings;
        new Silence().install();
        new ShotRunner().install();
        new InputDriver().install();
        new ScreenTests().install();
        new ServiceShots().install();
        new WirelessScreenTests().install();
        new CellTests().install();
        new Dev2Shots().install();
        new FaxShots().install();
        new ScreenTour().install();
        new GuiShots().install();
        new BlockShots().install();
        new LockCheck().install();
        new DemoLook().install();
    }

    /** Once, when the client is up. */
    public static void started(Minecraft client) {
        STARTED.forEach(listener -> listener.accept(client));
    }

    /** At the end of every client tick. */
    public static void tick(Minecraft client) {
        TICKS.forEach(listener -> listener.accept(client));
    }

    /** A chat or system message which the client received. */
    public static void message(Component message, boolean actionBar) {
        MESSAGES.forEach(listener -> listener.accept(message, actionBar));
    }

    static void onStarted(Consumer<Minecraft> listener) {
        STARTED.add(listener);
    }

    public static void onTick(Consumer<Minecraft> listener) {
        TICKS.add(listener);
    }

    static void onMessage(BiConsumer<Component, Boolean> listener) {
        MESSAGES.add(listener);
    }

    static String creativePage(CreativeModeInventoryScreen screen, CreativeModeTab tab) {
        return loader.creativePage(screen, tab);
    }
}
