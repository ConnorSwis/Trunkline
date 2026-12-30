package dev.trunkline.client;

import dev.trunkline.mod.TrunklineMod;
import net.minecraft.resources.ResourceLocation;

/**
 * Which lamps are lit, so that the loaders draw them full bright and they read in the dark: everything in
 * models/block/lights except the dark "off" ones. A loader may see the models as they are baked, or only the
 * finished quads, so there is one rule for each.
 */
public final class LightModels {
    private LightModels() {
    }

    /** Whether all of this model is lit. */
    public static boolean lit(ResourceLocation model) {
        return model.getNamespace().equals(TrunklineMod.ID) && model.getPath().startsWith("block/lights/")
                && !model.getPath().endsWith("_off");
    }

    /**
     * Whether a quad of a block's model is lit, told from the quad alone. Only the lamp models turn shading off
     * (LightModelsTest holds the models to that). Not told from the sprite's folder: the lit tower mast's model
     * also draws the arm under its lamp, with the mast's own texture.
     */
    public static boolean litQuad(boolean shaded, ResourceLocation sprite) {
        return !shaded && sprite.getNamespace().equals(TrunklineMod.ID) && !sprite.getPath().endsWith("_off");
    }
}
