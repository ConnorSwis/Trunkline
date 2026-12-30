package dev.trunkline.api;

/** A stream accepted by a listener. */
public record Connection(int socket, String address, int port) {
}
