package dev.trunkline.mod.block;

import dev.trunkline.core.graph.NodeSpec;
import java.util.Locale;
import java.util.Map;
import net.minecraft.util.StringRepresentable;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.EnumProperty;

/** The colour of a cable's jacket: none, or one of the sixteen dyes. */
public enum CableColour implements StringRepresentable {
    NONE, WHITE, ORANGE, MAGENTA, LIGHT_BLUE, YELLOW, LIME, PINK, GRAY, LIGHT_GRAY, CYAN, PURPLE, BLUE, BROWN,
    GREEN, RED, BLACK;

    public static final EnumProperty<CableColour> PROPERTY = EnumProperty.create("colour", CableColour.class);

    @Override
    public String getSerializedName() {
        return name().toLowerCase(Locale.ROOT);
    }

    public static CableColour of(DyeColor dye) {
        return valueOf(dye.getName().toUpperCase(Locale.ROOT));
    }

    /** The colour of the block, none for anything which is no cable. */
    public static CableColour of(BlockState state) {
        return state.hasProperty(PROPERTY) ? state.getValue(PROPERTY) : NONE;
    }

    /** RGB of the dye, or -1 for none. */
    public int rgb() {
        return this == NONE ? -1
                : DyeColor.byName(getSerializedName(), DyeColor.WHITE).getTextureDiffuseColor() & 0xFFFFFF;
    }

    /** Whether cables of the two colours link: as {@link NodeSpec#joins} has it. */
    public boolean joins(CableColour other) {
        return this == NONE || other == NONE || this == other;
    }

    /** Puts the colour of the block into its node's attributes, over anything stored. */
    static void describe(BlockState state, Map<String, String> attributes) {
        var colour = of(state);
        if (colour == NONE) attributes.remove(NodeSpec.COLOUR);
        else attributes.put(NodeSpec.COLOUR, colour.getSerializedName());
    }
}
