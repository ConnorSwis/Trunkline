package dev.trunkline.mod.locker;

import java.util.List;

/**
 * What a locker's screen shows. Somebody who is not the owner or an operator gets {@code manage} false and a
 * message and whether to offer the Manage button, nothing else. The keypad view is like that for everybody.
 *
 * @param message a key under {@code gui.trunkline.locker.msg}, or empty
 * @param fresh the slot, from 1, whose new code is to be shown large, or 0
 * @param key empty until the owner presses Show key
 * @param passwordSet whether the owner page has a password of its own; on the keypad, whether to offer Manage
 */
public record LockerView(boolean manage, String message, List<Slot> slots, int fresh, String address,
        String key, boolean attached, String ssid, List<Net> networks, boolean passwordSet) {

    public record Thing(String item, int count) {
    }

    public record Slot(boolean used, String code, boolean keep, List<Thing> things) {
    }

    public record Net(String ssid, String kind, String owner, boolean locked, int signal) {
    }

    static LockerView keypad(String message, boolean passwordSet) {
        return new LockerView(false, message, List.of(), 0, "", "", false, "", List.of(), passwordSet);
    }
}
