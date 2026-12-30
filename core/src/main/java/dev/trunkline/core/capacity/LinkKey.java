package dev.trunkline.core.capacity;

/** One shared resource: a cable link in one direction, a radio base, a backbone pair, a router. */
public record LinkKey(String id, boolean forward) {
    public LinkKey {
        if (id == null) throw new IllegalArgumentException("null");
    }
}
