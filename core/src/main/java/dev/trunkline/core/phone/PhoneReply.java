package dev.trunkline.core.phone;

/**
 * The outcome of a message or a sign-up, identified by the id the request was sent under. A message which
 * arrived has {@code state} "delivered" or "stored"; a sign-up has {@code number}, {@code account} and
 * {@code domain} (null if the exchange has none). Otherwise {@code error} says why.
 */
public record PhoneReply(String id, String state, String number, String account, String domain, String error) {
    public boolean ok() {
        return error == null;
    }

    public static PhoneReply failed(String id, String error) {
        return new PhoneReply(id, null, null, null, null, error);
    }
}
