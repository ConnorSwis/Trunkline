package dev.trunkline.mod.locker;

/** A click on a locker's screen. Slots are counted from 1. All but {@code Code} are for the owner or who has typed the password. */
public sealed interface LockerAction {
    record Close() implements LockerAction {
    }

    record Code(String code) implements LockerAction {
        @Override
        public String toString() {
            return "Code[]";
        }
    }

    record Open(int slot) implements LockerAction {
    }

    record NewCode(int slot) implements LockerAction {
    }

    record SetCode(int slot, String code) implements LockerAction {
        @Override
        public String toString() {
            return "SetCode[slot=" + slot + "]";
        }
    }

    record Keep(int slot, boolean on) implements LockerAction {
    }

    record Free(int slot) implements LockerAction {
    }

    /** Asks for the address, the key and the Wi-Fi networks in range. */
    record Network() implements LockerAction {
    }

    record NewKey() implements LockerAction {
    }

    record Attached(boolean on) implements LockerAction {
    }

    record Join(String ssid, String kind, String owner, String password) implements LockerAction {
        @Override
        public String toString() {
            return "Join[ssid=" + ssid + "]";
        }
    }

    record Leave() implements LockerAction {
    }

    /** The key is sent only after this. */
    record ShowKey() implements LockerAction {
    }

    record HideKey() implements LockerAction {
    }

    /** The owner page's password; empty removes it. */
    record SetPassword(String password) implements LockerAction {
        @Override
        public String toString() {
            return "SetPassword[]";
        }
    }

    /** Forgets that this player has typed the password. */
    record LockNow() implements LockerAction {
    }

    /** From the keypad: asks for the owner page's password, for somebody who is not the owner. */
    record OwnerPage() implements LockerAction {
    }
}
