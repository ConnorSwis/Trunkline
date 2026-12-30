package dev.trunkline.core.persist;

/** Saved data cannot be read. The caller must keep the original and not overwrite it. */
public final class PersistException extends RuntimeException {
    public PersistException(String message) {
        super(message);
    }
}
