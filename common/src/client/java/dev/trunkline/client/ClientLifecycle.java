package dev.trunkline.client;

import dan200.computercraft.api.client.turtle.TurtleUpgradeModeller;
import dev.trunkline.client.fax.FaxClient;
import dev.trunkline.client.phone.PhoneClient;
import dev.trunkline.client.screen.DeviceScreens;
import dev.trunkline.client.screen.ServiceClient;
import dev.trunkline.client.ui.DeviceNote;
import dev.trunkline.mod.ModContent;
import dev.trunkline.platform.ClientPayloadSink;
import dev.trunkline.platform.MenuScreenSink;
import dev.trunkline.platform.TurtleModellerSink;
import java.util.List;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;

/**
 * What the loaders' client code calls. The loaders only translate their events into these; what happens is
 * decided here and below. Lamp and cable models are the loaders' own.
 */
public final class ClientLifecycle {
    private ClientLifecycle() {
    }

    /**
     * Once, at start-up. Fabric calls this before {@link #payloads}, so that a missing screen library is reported
     * before a class which needs it is loaded; NeoForge calls it after registries are filled.
     */
    public static void setup() {
        DeviceScreens.requireLibrary();
    }

    /** Called at start-up, possibly before registries are filled: must not touch registry objects. */
    public static void payloads(ClientPayloadSink sink) {
        ClientPayloads.register(sink);
    }

    /** The key mappings for the loader to register, in order. */
    public static List<KeyMapping> keys() {
        return PhoneClient.keys();
    }

    /** At the end of every client tick. */
    public static void tick(Minecraft client) {
        PhoneClient.tick(client);
        DeviceNote.released(client);
    }

    /** Drawn over the HUD every frame. */
    public static void hud(GuiGraphics graphics) {
        PhoneClient.banner(graphics);
    }

    public static void joined() {
        PhoneClient.joined();
    }

    public static void left() {
        PhoneClient.left();
        DeviceNote.clear();
    }

    /** A right click with an item; anything but PASS stops the game's own handling. */
    public static InteractionResult useItem(Player player, Level level, InteractionHand hand) {
        return FaxClient.useItem(player, level, hand);
    }

    /** Names the screen of each menu; called when the menu types exist. */
    public static void menuScreens(MenuScreenSink sink) {
        FaxClient.menuScreens(sink);
    }

    /** Names the model of each turtle upgrade; called when the upgrade types exist. */
    public static void turtleModellers(TurtleModellerSink sink) {
        sink.add(ModContent.TURTLE_NIC, TurtleUpgradeModeller.flatItem());
    }
}
