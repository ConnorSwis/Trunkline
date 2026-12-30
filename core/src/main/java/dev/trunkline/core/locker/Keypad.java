package dev.trunkline.core.locker;

import java.util.ArrayDeque;

/** Five wrong codes within a minute lock a locker's keypad for a minute. Times are in ticks. */
public final class Keypad {
    public static final int WRONG = 5;
    public static final int WINDOW = 1200;
    public static final int LOCKED = 1200;

    private final ArrayDeque<Long> wrong = new ArrayDeque<>();
    private long until = Long.MIN_VALUE;

    public boolean locked(long now) {
        return now < until;
    }

    /** A code which no slot has was typed. True if that locks the keypad. */
    public boolean wrong(long now) {
        wrong.addLast(now);
        while (now - wrong.getFirst() >= WINDOW) wrong.removeFirst();
        if (wrong.size() < WRONG) return false;
        wrong.clear();
        until = now + LOCKED;
        return true;
    }
}
