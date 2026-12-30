package dev.trunkline.mod.gui.screen;

import java.util.List;
import net.minecraft.core.BlockPos;

/**
 * A network relay. {@code key} is empty until the player asked for it on this screen. {@code sides} are always six,
 * by the number of the direction (down, up, north, south, west, east).
 */
public record RelayView(BlockPos pos, boolean manage, int revision, Health health, String name, String address,
        int portNumber, boolean keySet, String key, boolean attached, List<Side> sides, boolean passwordSet,
        String deviceId) implements ScreenView {
    public record Side(int side, int input, int output) {
    }
}
