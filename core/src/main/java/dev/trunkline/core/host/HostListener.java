package dev.trunkline.core.host;

/** A Java service running on a built-in host, in place of a Lua program. */
public interface HostListener {
    /** Same events as a computer receives. Called after the engine lock is released. */
    void event(String name, Object... args);

    /** Called once per engine tick, under the engine lock. */
    default void tick(long now) {
    }
}
