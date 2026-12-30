package dev.trunkline.core.engine;

/** Receives computer events. Called after the engine lock is released, possibly from any thread. */
@FunctionalInterface
public interface EventSink {
    void event(int hostId, String name, Object... args);
}
