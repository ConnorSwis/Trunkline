package dev.trunkline.mod.gui.screen;

import java.util.List;
import net.minecraft.core.BlockPos;

/**
 * The Facts page of a device screen: its exact figures, read by the server from what enforces them.
 * {@code kind} picks the words of the page; {@code comparator} is what a comparator reads now, or -1;
 * {@code accent} is the colour the owner dyed it, or -1; {@code peripheral} may be empty.
 */
public record FactsView(BlockPos pos, String kind, String peripheral, int comparator, int accent, List<Row> rows) {
    /** One figure: what it is and how much. */
    public record Row(Health.Msg label, Health.Msg value) {
    }
}
