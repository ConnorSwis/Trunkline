package dev.trunkline.client.ui;

import dev.trunkline.mod.device.DevicePackets;
import dev.trunkline.platform.ClientPlatform;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;

/**
 * "Reset" on a device screen (internet contract section 14): the words of the confirmation and the request. The
 * server decides who may; the screen only offers it to players who manage the device.
 */
public final class DeviceReset {
    private DeviceReset() {
    }

    public static Component label() {
        return Theme.t("device.reset.button");
    }

    public static Component title() {
        return Theme.t("device.reset.title");
    }

    public static Component warning() {
        return Theme.t("device.reset.text");
    }

    /** The button of a kit screen's title row; asks once, then closes the screen, which showed the old settings. */
    public static Btn button(KitScreen screen, BlockPos pos) {
        return Ui.button("reset-device", label(), Icon.RESET, Btn.Style.DANGER, screen.accent,
                () -> screen.confirm(title(), warning(), label(), () -> send(screen, pos)));
    }

    /** After the player confirmed. */
    public static void send(net.minecraft.client.gui.screens.Screen screen, BlockPos pos) {
        ClientPlatform.get().send(new DevicePackets.Reset(pos));
        // A screen with a container closes it too.
        if (Minecraft.getInstance().screen == screen) screen.onClose();
    }
}
