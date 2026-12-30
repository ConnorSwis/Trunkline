package dev.trunkline.api;

/** One diagnostic step: what was checked, whether it works, and an English description. */
public record Diagnosis(String check, boolean ok, String detail) {
}
