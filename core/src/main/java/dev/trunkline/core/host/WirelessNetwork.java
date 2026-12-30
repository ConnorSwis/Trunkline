package dev.trunkline.core.host;

/**
 * A wireless network in range: {@code kind} is "ap" or "tower", {@code locked} means a key is needed,
 * {@code distance} is in blocks to the nearest such base, {@code joined} means the interface is using it now.
 * {@code carrier} is the exchange domain that base announces, or null. {@code signal} is 1..4. {@code owner}
 * identifies who placed that base, or is "".
 */
public record WirelessNetwork(String ssid, String kind, boolean locked, double distance, boolean joined,
        String carrier, int signal, String owner) {
    /** 4 within a quarter of the range, then one bar less for each further quarter; 0 out of range. */
    public static int signal(double distance, double range) {
        if (distance > range) return 0;
        return range <= 0 ? 4 : Math.max(1, 4 - (int) Math.max(0, Math.ceil(distance * 4 / range) - 1));
    }
}
