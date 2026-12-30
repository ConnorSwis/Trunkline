package dev.trunkline.core.engine;

/** An expected failure with a stable code; Lua sees it as {@code nil, code, message}. */
public final class NetException extends RuntimeException {
    public final String code;

    public NetException(String code, String message) {
        super(message, null, false, false);
        this.code = code;
    }

    public NetException(DropReason reason) {
        this(reason.code, reason.message);
    }
}
