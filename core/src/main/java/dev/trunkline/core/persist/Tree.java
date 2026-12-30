package dev.trunkline.core.persist;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Neutral persisted compound that the mod maps to NBT. Values are only: {@code Long}, {@code String},
 * {@code byte[]}, {@code Tree}, {@code List<Tree>} and {@code List<String>}.
 */
public final class Tree {
    private final Map<String, Object> values = new LinkedHashMap<>();

    public Map<String, Object> asMap() {
        return Collections.unmodifiableMap(values);
    }

    /** Stores a value of one of the supported types (used when reading NBT back). */
    public Tree put(String key, Object value) {
        switch (value) {
            case Long ignored -> {
            }
            case String ignored -> {
            }
            case byte[] ignored -> {
            }
            case Tree ignored -> {
            }
            case List<?> list -> {
                boolean trees = list.stream().allMatch(e -> e instanceof Tree);
                boolean strings = list.stream().allMatch(e -> e instanceof String);
                if (!trees && !strings) throw new IllegalArgumentException("unsupported list in " + key);
            }
            default -> throw new IllegalArgumentException("unsupported value for " + key);
        }
        values.put(key, value);
        return this;
    }

    public Tree put(String key, long value) {
        values.put(key, value);
        return this;
    }

    public boolean has(String key) {
        return values.containsKey(key);
    }

    private <T> T require(String key, Class<T> type) {
        var value = values.get(key);
        if (!type.isInstance(value)) throw new PersistException("missing or wrong type: " + key);
        return type.cast(value);
    }

    public long getLong(String key) {
        return require(key, Long.class);
    }

    public int getInt(String key) {
        return Math.toIntExact(getLong(key));
    }

    public String getString(String key) {
        return require(key, String.class);
    }

    public byte[] getBytes(String key) {
        return require(key, byte[].class);
    }

    public Tree getTree(String key) {
        return require(key, Tree.class);
    }

    public List<Tree> getTrees(String key) {
        var out = new ArrayList<Tree>();
        for (var element : require(key, List.class)) {
            if (!(element instanceof Tree tree)) throw new PersistException("wrong element type: " + key);
            out.add(tree);
        }
        return out;
    }

    public List<String> getStrings(String key) {
        var out = new ArrayList<String>();
        for (var element : require(key, List.class)) {
            if (!(element instanceof String s)) throw new PersistException("wrong element type: " + key);
            out.add(s);
        }
        return out;
    }
}
