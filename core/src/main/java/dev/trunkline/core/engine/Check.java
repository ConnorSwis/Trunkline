package dev.trunkline.core.engine;

/** One diagnostic step. */
public record Check(String name, boolean ok, String detail) {
}
