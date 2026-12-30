package dev.trunkline.core.host;

/**
 * What a router gives one device, as the device's own computer may know it: the state word of its record (blocked,
 * waiting, ended, used_up, active, closed or open) and the speed limits in bytes a second, 0 for none.
 */
public record Serving(String state, long down, long up) {
}
