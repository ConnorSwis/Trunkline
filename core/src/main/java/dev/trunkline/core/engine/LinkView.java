package dev.trunkline.core.engine;

import dev.trunkline.core.capacity.Sample;
import dev.trunkline.core.graph.Medium;

/** One connection of a device. {@code port} is -1 for devices without ports; samples are null when unused. */
public record LinkView(int port, String id, Medium medium, String neighbour, boolean up, long limit, Sample out,
        Sample in) {
}
