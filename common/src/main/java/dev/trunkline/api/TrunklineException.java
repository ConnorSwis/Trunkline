package dev.trunkline.api;

/**
 * An operation the network refused. {@link #code()} is one of the stable lower-case codes of the Lua API
 * ({@code timeout refused reset closed unreachable no_route no_address link_down host_down too_large
 * rate_limited limit in_use invalid denied not_found firewall queue_full exists}).
 */
public final class TrunklineException extends RuntimeException {
    private final String code;

    public TrunklineException(String code, String message) {
        super(message);
        this.code = code;
    }

    public String code() {
        return code;
    }
}
