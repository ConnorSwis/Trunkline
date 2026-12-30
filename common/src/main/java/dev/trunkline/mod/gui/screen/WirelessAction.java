package dev.trunkline.mod.gui.screen;

/**
 * What the access point, tower, backbone and network interface screens can ask for, besides the name and device
 * password actions they share with the other screens. Nothing in one is trusted.
 */
public sealed interface WirelessAction {
    /** {@code open} removes the password; otherwise {@code key} becomes the new one (1 to 64 characters). */
    record SetSecurity(boolean open, String key) implements WirelessAction {
    }

    /** The exchange domain announced to phones; empty removes it. */
    record SetCarrier(String carrier) implements WirelessAction {
    }

    record Block(String device) implements WirelessAction {
    }

    record Unblock(String device) implements WirelessAction {
    }

    /** {@code other} is the position of the other backbone terminal. */
    record Pair(String other) implements WirelessAction {
    }

    record Unpair() implements WirelessAction {
    }

    /** With {@code manual} false the other fields are ignored. Empty router address and DNS mean none. */
    record SetAddress(boolean manual, String address, String router, String dns) implements WirelessAction {
    }
}
