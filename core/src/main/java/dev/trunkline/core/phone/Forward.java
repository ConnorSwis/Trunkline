package dev.trunkline.core.phone;

/** Call forwarding this phone asks its exchange for. {@code always} false means only when it cannot be reached. */
public record Forward(String to, boolean always) {
    public Forward {
        if (to == null || PhoneNames.parse(to) == null) {
            throw new dev.trunkline.core.engine.NetException("invalid", "forward to number or number@domain");
        }
    }
}
