package dev.trunkline.mod.gui.screen;

import net.minecraft.core.BlockPos;

/**
 * What a device screen shows, built by the server for one player. It holds state only: the client decides how to
 * draw it and in which language.
 */
public sealed interface ScreenView permits RouterView, SwitchView,
        RadioView, BackboneView, NicView, TapView, RelayView {
    BlockPos pos();

    /** Whether the player may change anything. Without it, the view holds only what anybody may see. */
    boolean manage();

    /** Sent back with every change, so that a change of something already changed is refused. */
    int revision();

    Health health();

    String name();
}
