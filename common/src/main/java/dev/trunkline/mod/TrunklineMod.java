package dev.trunkline.mod;

import net.minecraft.resources.ResourceLocation;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** The mod's id and log. The loaders start the mod; see {@link Lifecycle}. */
public final class TrunklineMod {
    public static final String ID = "trunkline";
    public static final Logger LOG = LoggerFactory.getLogger(ID);

    private TrunklineMod() {
    }

    public static ResourceLocation id(String path) {
        return ResourceLocation.fromNamespaceAndPath(ID, path);
    }
}
