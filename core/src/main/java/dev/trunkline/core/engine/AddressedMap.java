package dev.trunkline.core.engine;

import dev.trunkline.core.addr.Ip4;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.BiConsumer;
import java.util.function.Function;

/**
 * A sorted map which counts the addresses its values name, so that asking whether any value has an address is a
 * lookup and not a walk. {@link #put} and {@link #remove} are the only ways to change it.
 */
final class AddressedMap<K, V> {
    private final Map<K, V> values = new TreeMap<>();
    private final Map<Ip4, Integer> counts = new HashMap<>();
    private final Function<V, Ip4> first;
    private final Function<V, Ip4> second;

    /** Both functions give an address of a value, or null. */
    AddressedMap(Function<V, Ip4> first, Function<V, Ip4> second) {
        this.first = first;
        this.second = second;
    }

    void put(K key, V value) {
        var old = values.put(key, value);
        if (old != null) count(old, -1);
        count(value, 1);
    }

    void remove(K key) {
        var old = values.remove(key);
        if (old != null) count(old, -1);
    }

    private void count(V value, int by) {
        count(first.apply(value), by);
        count(second.apply(value), by);
    }

    private void count(Ip4 address, int by) {
        if (address != null) counts.merge(address, by, (a, b) -> a + b == 0 ? null : a + b);
    }

    boolean holds(Ip4 address) {
        return counts.containsKey(address);
    }

    V get(K key) {
        return values.get(key);
    }

    boolean containsKey(K key) {
        return values.containsKey(key);
    }

    int size() {
        return values.size();
    }

    Set<Map.Entry<K, V>> entrySet() {
        return Collections.unmodifiableMap(values).entrySet();
    }

    void forEach(BiConsumer<? super K, ? super V> action) {
        values.forEach(action);
    }
}
