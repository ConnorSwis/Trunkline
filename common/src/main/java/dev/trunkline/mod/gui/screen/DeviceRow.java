package dev.trunkline.mod.gui.screen;

/**
 * A computer or telephone. {@code name} is what the owner of the router calls it (empty if nothing),
 * {@code label} the computer's own label. {@code port} is -1 if it is not there now.
 */
public record DeviceRow(String id, int port, String address, String name, String label, Kind kind, int computer,
        String reserved, boolean blocked, boolean online, boolean attached, long rxBytes, long txBytes) {
    public enum Kind {
        COMPUTER, WIRELESS, PHONE, REGISTRY, AWAY
    }
}
