package dev.trunkline.mod.block;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.state.properties.Property;

/**
 * Which sides of its block space a patch cable lies on, as the bits of the directions.
 */
public final class SidesProperty extends Property<Integer> {
    private static final List<Integer> VALUES = IntStream.range(1, 64).boxed().toList();

    SidesProperty() {
        super("sides", Integer.class);
    }

    @Override
    public Collection<Integer> getPossibleValues() {
        return VALUES;
    }

    /** The sides' names, as in {@code down_north}. */
    @Override
    public String getName(Integer value) {
        var out = new ArrayList<String>(6);
        for (var side : Direction.values()) {
            if ((value & 1 << side.ordinal()) != 0) out.add(side.getName().toLowerCase(Locale.ROOT));
        }
        return out.stream().collect(Collectors.joining("_"));
    }

    @Override
    public Optional<Integer> getValue(String name) {
        return VALUES.stream().filter(value -> getName(value).equals(name)).findFirst();
    }
}
