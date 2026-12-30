package dev.trunkline.core.engine;

import dev.trunkline.core.graph.NodePos;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.Set;

/** Fault injection for tests, applied to every hop. Deterministic for a given engine seed. */
public final class Faults {
    private final Random random;
    private double loss;
    private double duplicate;
    private double reorder;
    private long delayUs;
    private long jitterUs;
    private final List<Set<NodePos>> partitions = new ArrayList<>();

    Faults(long seed) {
        random = new Random(seed ^ 0x5eed);
    }

    private static double probability(double p) {
        if (!(p >= 0 && p <= 1)) throw new IllegalArgumentException("probability must be 0..1");
        return p;
    }

    public synchronized Faults loss(double p) {
        loss = probability(p);
        return this;
    }

    public synchronized Faults duplicate(double p) {
        duplicate = probability(p);
        return this;
    }

    public synchronized Faults reorder(double p) {
        reorder = probability(p);
        return this;
    }

    public synchronized Faults delay(long millis, long jitterMillis) {
        delayUs = millis * 1000;
        jitterUs = jitterMillis * 1000;
        return this;
    }

    /** Cuts all traffic between the given nodes and every other node, until {@link #heal}. */
    public synchronized Faults partition(Set<NodePos> side) {
        partitions.add(Set.copyOf(side));
        return this;
    }

    public synchronized Faults heal() {
        partitions.clear();
        return this;
    }

    public synchronized Faults clear() {
        loss = duplicate = reorder = 0;
        delayUs = jitterUs = 0;
        return heal();
    }

    synchronized boolean separated(NodePos a, NodePos b) {
        return partitions.stream().anyMatch(side -> side.contains(a) != side.contains(b));
    }

    synchronized boolean lose() {
        return loss > 0 && random.nextDouble() < loss;
    }

    synchronized int copies() {
        return duplicate > 0 && random.nextDouble() < duplicate ? 2 : 1;
    }

    synchronized long extraDelayUs() {
        long extra = delayUs;
        if (jitterUs > 0) extra += (long) (random.nextDouble() * jitterUs);
        // A reordered packet is held back for a few ticks so that later ones overtake it.
        if (reorder > 0 && random.nextDouble() < reorder) extra += 50_000L * (1 + random.nextInt(4));
        return extra;
    }
}
