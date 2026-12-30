package dev.trunkline.core.tap;

/** A running cable tap. */
public interface Tap extends AutoCloseable {
    /** Packets which were not copied because more passed in one tick than a tap takes. */
    long missed();

    /** Stops copying. Safe to call twice. */
    @Override
    void close();
}
