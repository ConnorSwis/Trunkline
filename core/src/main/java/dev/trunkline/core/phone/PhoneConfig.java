package dev.trunkline.core.phone;

import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.registry.DnsNames;

/**
 * Settings of one telephone. Only {@code number} is required. With an {@code exchange} (address[:port] or a
 * name) or a {@code domain} the phone registers there; {@code account} defaults to the number. The password is
 * the raw bytes a program supplied, or null for an exchange with open registration.
 */
public record PhoneConfig(String number, String domain, String exchange, String account, byte[] password) {
    public static final int MAX_PASSWORD = 128;

    public PhoneConfig {
        if (!PhoneNames.isNumber(number)) throw invalid("number must be 1..32 of 0-9 A-Z a-z * # + . _ -");
        if (domain != null && !DnsNames.isHostName(domain)) throw invalid("domain is not a valid name");
        if (exchange != null && PhoneNames.endpoint(exchange) == null
                && (!DnsNames.isHostName(exchange) || exchange.matches("[0-9.]+"))) {
            throw invalid("exchange must be an address, address:port or a name");
        }
        if (account != null && !PhoneNames.isNumber(account)) throw invalid("account has the same syntax as a number");
        if (password != null && (password.length < 1 || password.length > MAX_PASSWORD)) {
            throw invalid("password must be 1..128 bytes");
        }
        password = password == null ? null : password.clone();
    }

    private static NetException invalid(String message) {
        return new NetException("invalid", message);
    }

    @Override
    public byte[] password() {
        return password == null ? null : password.clone();
    }

    public String accountName() {
        return account != null ? account : number;
    }

    /** {@code number@domain}, or the bare number. */
    public String identity() {
        return domain == null ? number : number + "@" + domain;
    }

    /** Whether there is somewhere to register. */
    public boolean hasExchange() {
        return exchange != null || domain != null;
    }

    @Override
    public String toString() {
        return "PhoneConfig[" + identity() + ", exchange=" + exchange + "]"; // never the password
    }
}
