package dev.trunkline.core.persist;

import java.util.List;
import java.util.function.UnaryOperator;

/**
 * Brings saved data up to the current version one step at a time. Step {@code i} turns version {@code i + 1}
 * into version {@code i + 2}. Saved data begins with {@link #header}; without it, it is of an earlier version of
 * the mod and is refused. The stored tree is never modified, and unknown (future or nonsensical) versions
 * are refused so that the caller keeps them as they are.
 */
public final class Migrations {
    /** Present in every save since 0.4.0-dev.1. */
    private static final String MARKER = "since";
    private static final String SINCE = "0.4.0-dev.1";
    /** The sentence for data without the marker. */
    public static final String EARLIER = "This world was saved by a version of Trunkline before " + SINCE
            + " and does not open; its saved files are left as they are.";

    private final List<UnaryOperator<Tree>> steps;

    public Migrations(List<UnaryOperator<Tree>> steps) {
        this.steps = List.copyOf(steps);
    }

    public long currentVersion() {
        return steps.size() + 1;
    }

    /** Whether stored data was saved by a version before the marker: it has a version and no marker. */
    public static boolean earlier(Tree stored) {
        return stored.has("version") && !stored.has(MARKER);
    }

    /** A new tree of the current version, to save into. */
    public Tree header() {
        return new Tree().put(MARKER, SINCE).put("version", currentVersion());
    }

    /** A tree of the current version. */
    public Tree upgrade(Tree stored) {
        if (earlier(stored)) throw new PersistException(EARLIER);
        long version = stored.getLong("version");
        if (version < 1 || version > currentVersion()) {
            throw new PersistException("unsupported network data version " + version);
        }
        var tree = stored;
        for (long from = version; from < currentVersion(); from++) {
            // A shallow copy, so that a step may add and replace entries freely.
            var next = new Tree();
            tree.asMap().forEach(next::put);
            tree = steps.get((int) from - 1).apply(next).put("version", from + 1);
        }
        return tree;
    }
}
