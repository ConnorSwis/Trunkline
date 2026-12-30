package dev.trunkline.core.locker;

/** A refused locker operation: a short code for programs and a sentence for people. */
public final class LockerException extends RuntimeException {
    public final String code;

    public LockerException(String code, String message) {
        super(message);
        this.code = code;
    }
}
