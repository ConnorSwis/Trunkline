package dev.trunkline.core;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Makes what goes to a computer safe to convert. ComputerCraft turns one Java object which is in a result twice (the
 * shared empty list of {@code List.of()}, say) into one Lua table twice, which {@code textutils.serialiseJSON} refuses.
 * Everything which hands a table to a computer, as a result or in an event, passes it through here.
 */
public final class LuaValues {
    private LuaValues() {
    }

    /**
     * The value with a new table for every map, collection and array in it; anything else is itself. One pass, so it
     * costs no more than the conversion which follows.
     */
    public static Object fresh(Object value) {
        if (value instanceof Map<?, ?> map) {
            var out = LinkedHashMap.newLinkedHashMap(map.size());
            map.forEach((key, each) -> out.put(key, fresh(each)));
            return out;
        }
        if (value instanceof Collection<?> collection) {
            var out = new ArrayList<>(collection.size());
            for (var each : collection) out.add(fresh(each));
            return out;
        }
        if (value instanceof Object[] array) return freshAll(array);
        return value;
    }

    /** The values of a call or an event, each as {@link #fresh} gives it. */
    public static Object[] freshAll(Object... values) {
        if (values == null) return null;
        var out = new Object[values.length];
        for (int i = 0; i < values.length; i++) out[i] = fresh(values[i]);
        return out;
    }
}
