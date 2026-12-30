package dev.trunkline.core.locker;

import java.util.random.RandomGenerator;

/**
 * The six slots of a locker: each is free, or in use with a 4 digit code
 * which no other slot of the locker has. Slots are counted from 0 here and from 1 for programs and people. What
 * lies in the slots is not kept here; the caller says whether a slot holds anything.
 */
public final class LockerBook {
    public static final int SLOTS = 6;
    private static final int CODES = 10_000;

    private final String[] codes = new String[SLOTS];
    private final boolean[] keep = new boolean[SLOTS];

    public static boolean validCode(String code) {
        if (code == null || code.length() != 4) return false;
        for (int i = 0; i < 4; i++) {
            if (code.charAt(i) < '0' || code.charAt(i) > '9') return false;
        }
        return true;
    }

    private static void check(int slot) {
        if (slot < 0 || slot >= SLOTS) throw new LockerException("invalid", "a locker has slots 1 to " + SLOTS);
    }

    public boolean used(int slot) {
        check(slot);
        return codes[slot] != null;
    }

    /** The code of a used slot, or an empty string. */
    public String code(int slot) {
        check(slot);
        return codes[slot] == null ? "" : codes[slot];
    }

    public boolean keep(int slot) {
        check(slot);
        return keep[slot];
    }

    /** The used slot with this code, or -1. */
    public int find(String code) {
        for (int slot = 0; slot < SLOTS; slot++) {
            if (codes[slot] != null && codes[slot].equals(code)) return slot;
        }
        return -1;
    }

    private String fresh(RandomGenerator random) {
        while (true) {
            var digits = Integer.toString(random.nextInt(CODES) + CODES).substring(1);
            if (find(digits) < 0) return digits;
        }
    }

    /**
     * Gives the slot a code, which takes the slot into use: a random one if {@code code} is null. Returns the
     * code.
     */
    public String setCode(int slot, String code, RandomGenerator random) {
        check(slot);
        if (code == null) {
            code = fresh(random);
        } else {
            if (!validCode(code)) throw new LockerException("invalid", "a code is 4 digits");
            int has = find(code);
            if (has >= 0 && has != slot) throw new LockerException("taken", "another slot has that code");
        }
        codes[slot] = code;
        return code;
    }

    /** Frees the slot and forgets its code. Only an empty slot can be freed. */
    public void clear(int slot, boolean empty) {
        check(slot);
        if (!empty) throw new LockerException("not_empty", "take the things out first");
        codes[slot] = null;
        keep[slot] = false;
    }

    public void keep(int slot, boolean on) {
        if (!used(slot)) throw new LockerException("free", "that slot has no code");
        keep[slot] = on;
    }

    /**
     * A slot was closed which held something or not when it was opened, and does or does not now. It becomes free
     * if it was emptied and its code is not kept. A slot which was opened empty stays as it was, so that a code
     * set ahead of time is not lost by trying it early. True if the slot was freed.
     */
    public boolean closed(int slot, boolean hadItems, boolean hasItems) {
        check(slot);
        if (codes[slot] == null || keep[slot] || !hadItems || hasItems) return false;
        codes[slot] = null;
        return true;
    }

    /** Gives every slot which holds something but has no code a fresh one. True if any did. */
    public boolean adopt(boolean[] occupied, RandomGenerator random) {
        boolean changed = false;
        for (int slot = 0; slot < SLOTS; slot++) {
            if (occupied[slot] && codes[slot] == null) {
                codes[slot] = fresh(random);
                changed = true;
            }
        }
        return changed;
    }

    public void reset() {
        for (int slot = 0; slot < SLOTS; slot++) {
            codes[slot] = null;
            keep[slot] = false;
        }
    }

    /** Puts back a saved slot. A bad or doubled code leaves the slot free, for {@link #adopt} to mend. */
    public void restore(int slot, String code, boolean kept) {
        if (slot < 0 || slot >= SLOTS || !validCode(code) || find(code) >= 0) return;
        codes[slot] = code;
        keep[slot] = kept;
    }

    public boolean anyUsed() {
        for (var code : codes) {
            if (code != null) return true;
        }
        return false;
    }
}
