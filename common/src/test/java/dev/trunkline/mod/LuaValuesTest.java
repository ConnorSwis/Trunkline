package dev.trunkline.mod;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.trunkline.core.LuaValues;
import java.util.Collection;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** No two tables of a result may be one Java object: ComputerCraft would hand a program the same table twice. */
class LuaValuesTest {
    private static void once(Object value, Set<Object> seen) {
        if (value instanceof Map<?, ?> map) {
            assertTrue(seen.add(map), "a table twice: " + map);
            map.values().forEach(each -> once(each, seen));
        } else if (value instanceof Collection<?> collection) {
            assertTrue(seen.add(collection), "a table twice: " + collection);
            collection.forEach(each -> once(each, seen));
        }
    }

    @Test
    void sharedTablesBecomeSeparateOnes() {
        var shared = Map.of("name", "a", "list", List.of());
        var value = Map.of("firewall", List.of(), "forwards", List.of(), "one", shared, "two", shared,
                "rows", List.of(shared, shared, new Object[] { List.of(), List.of() }), "none", Map.of());
        var result = LuaValues.freshAll(value, value, "text", null);
        var seen = java.util.Collections.newSetFromMap(new IdentityHashMap<Object, Boolean>());
        once(result[0], seen);
        once(result[1], seen);
        assertEquals("text", result[2]);
        var copy = (Map<?, ?>) result[0];
        assertEquals(List.of(), copy.get("firewall"));
        assertEquals(shared, copy.get("two"));
        assertEquals(3, ((List<?>) copy.get("rows")).size());
    }
}
