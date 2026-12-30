package dev.trunkline.core.phone;

import dev.trunkline.core.addr.Ip4;
import dev.trunkline.core.registry.DnsNames;

/** Identity syntax: {@code number@domain}, {@code number} (own exchange) or {@code ip:a.b.c.d[:port]}. */
public final class PhoneNames {
    static final int PORT = 5060;
    static final int MAX_NUMBER = 32;

    /** Exactly one of {@code address} and {@code number} is set. */
    public record Identity(String number, String domain, Ip4 address, int port) {
        @Override
        public String toString() {
            if (address != null) return "ip:" + address + (port == PORT ? "" : ":" + port);
            return domain == null ? number : number + "@" + domain;
        }
    }

    private PhoneNames() {
    }

    static boolean isNumber(String text) {
        return text != null && text.matches("[0-9A-Za-z*#+._-]{1," + MAX_NUMBER + "}");
    }

    /** {@code a.b.c.d[:port]} as {@code Identity} with an address, or null. */
    static Identity endpoint(String text) {
        int colon = text.indexOf(':');
        try {
            var address = Ip4.parse(colon < 0 ? text : text.substring(0, colon));
            int port = PORT;
            if (colon >= 0) {
                var digits = text.substring(colon + 1);
                if (!digits.matches("[0-9]{1,5}")) return null;
                port = Integer.parseInt(digits);
            }
            if (port < 1 || port > 65535 || address.equals(Ip4.ANY) || address.equals(Ip4.BROADCAST)) return null;
            return new Identity(null, null, address, port);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /** Null if the text is not an identity. */
    public static Identity parse(String text) {
        if (text == null || text.length() > 128) return null;
        if (text.startsWith("ip:")) return endpoint(text.substring(3));
        int at = text.indexOf('@');
        var number = at < 0 ? text : text.substring(0, at);
        var domain = at < 0 ? null : text.substring(at + 1);
        if (!isNumber(number) || domain != null && !DnsNames.isHostName(domain)) return null;
        return new Identity(number, domain, null, 0);
    }

    /** The method of a datagram which is a well-formed telephone message, or null. */
    public static String signal(byte[] data) {
        var message = PhoneWire.parse(data);
        return message == null ? null : message.method();
    }
}
