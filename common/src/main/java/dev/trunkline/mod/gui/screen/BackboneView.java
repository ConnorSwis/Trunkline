package dev.trunkline.mod.gui.screen;

import java.util.List;
import net.minecraft.core.BlockPos;

/**
 * A backbone terminal. {@code partner} is meaningful only when {@code paired}. {@code selected} says which
 * terminal the player's analyzer remembers: none, this one or another. {@code others} are the other terminals
 * the player may link to.
 */
public record BackboneView(BlockPos pos, boolean manage, int revision, Health health, String name, boolean enabled,
        boolean paired, BlockPos partner, String partnerDimension, boolean partnerPresent, boolean analyzer,
        Selected selected, List<Other> others, boolean passwordSet, String deviceId) implements ScreenView {
    public enum Selected {
        NONE, THIS, OTHER
    }

    /** {@code distance} is -1 in another dimension. {@code linkedTo} is meaningful only when {@code paired}. */
    public record Other(String key, BlockPos pos, String dimension, boolean paired, BlockPos linkedTo,
            int distance) {
    }
}
