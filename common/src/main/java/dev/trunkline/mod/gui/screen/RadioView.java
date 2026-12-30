package dev.trunkline.mod.gui.screen;

import java.util.List;
import net.minecraft.core.BlockPos;

/**
 * An access point or radio tower. {@code name} is its network name or channel. The password itself is never
 * sent. Without permission the lists are empty.
 */
public record RadioView(BlockPos pos, boolean manage, int revision, Health health, String name, boolean tower,
        boolean secured, String carrier, int range, int masts, int maxMasts, int mastRange, boolean wired,
        List<Client> clients, List<Blocked> blocked, List<Nearby> nearby, List<Linked> linked, boolean passwordSet,
        String deviceId, boolean carriers, List<LeaseRow> leases) implements ScreenView {
    /** What a carrier leases here; {@code state} is active, exhausted, expired or suspended. */
    public record LeaseRow(String carrier, long rate, long allowance, String state, long moved) {
    }

    /** A connected device; {@code computer} is -1 for a telephone. */
    public record Client(String device, String name, int computer, String address, int distance) {
    }

    public record Blocked(String device, String name) {
    }

    /** A channel other towers around here use. */
    public record Nearby(String channel, int towers, boolean yours, int distance) {
    }

    /** A tower linked to this one by radio; {@code direction} is north, south, east or west. */
    public record Linked(BlockPos pos, int distance, String direction) {
    }
}
