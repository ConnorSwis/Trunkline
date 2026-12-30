package dev.trunkline.core.capacity;

/**
 * The last five seconds of one resource: bytes a second carried, the limit (bytes a second, 0 unknown), how long
 * a new packet would wait, and the packets refused.
 */
public record Sample(long bytesPerSecond, long limit, long queueUs, long drops) {
}
