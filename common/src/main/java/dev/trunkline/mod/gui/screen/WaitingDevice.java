package dev.trunkline.mod.gui.screen;

/**
 * A device which a router or switch has not let in. {@code name} may be empty; {@code kind} is a NodeKind's name,
 * {@code house} a home router, {@code owner} its owner's player name or empty, {@code side} the router's side it is
 * on or -1.
 */
public record WaitingDevice(String id, String name, String kind, long seconds, boolean house, String owner,
        int side) {
}
