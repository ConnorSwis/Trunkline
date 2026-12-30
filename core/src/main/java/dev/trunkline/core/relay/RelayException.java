package dev.trunkline.core.relay;

/** A refused relay operation: a short code for programs and a sentence for people. */
public final class RelayException extends RuntimeException {
    public final String code;

    public RelayException(String code, String message) {
        super(message);
        this.code = code;
    }
}
