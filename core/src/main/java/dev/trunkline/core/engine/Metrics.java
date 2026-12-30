package dev.trunkline.core.engine;

import java.util.Map;

public record Metrics(long ticks, long hops, long delivered, long forwarded, Map<DropReason, Long> drops, int inFlight) {
    public long drops(DropReason reason) {
        return drops.getOrDefault(reason, 0L);
    }
}
