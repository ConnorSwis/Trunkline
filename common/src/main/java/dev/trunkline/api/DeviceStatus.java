package dev.trunkline.api;

/**
 * One block of the network. {@code kind} is the lower-case node kind ({@code router}, {@code switch},
 * {@code nic}, {@code cable} and so on); {@code deviceId} is null for cables and masts. Counters are of the
 * traffic through the block since the server started.
 */
public record DeviceStatus(String kind, String deviceId, boolean linked, long rxPackets, long txPackets, long rxBytes,
        long txBytes, long drops) {
}
