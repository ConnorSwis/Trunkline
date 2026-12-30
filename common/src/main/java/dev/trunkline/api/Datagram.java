package dev.trunkline.api;

/** A received datagram. */
public record Datagram(String address, int port, byte[] data) {
}
