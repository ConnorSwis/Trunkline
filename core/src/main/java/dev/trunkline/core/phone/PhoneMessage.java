package dev.trunkline.core.phone;

import dev.trunkline.core.addr.Ip4;

/**
 * A text message which arrived at a phone. {@code from} and {@code to} are what the sender claims;
 * {@code fromExchange} says that it came from the exchange this phone is registered with, which checked that
 * the sender holds that number. {@code verified} means a signature proves the sender (commerce.md 7). Otherwise show {@code source} beside the claim.
 */
public record PhoneMessage(String id, String from, String to, String text, long sentAt, Ip4 source,
        boolean fromExchange, boolean verified) {
    public PhoneMessage(String id, String from, String to, String text, long sentAt, Ip4 source,
            boolean fromExchange) {
        this(id, from, to, text, sentAt, source, fromExchange, false);
    }
}
