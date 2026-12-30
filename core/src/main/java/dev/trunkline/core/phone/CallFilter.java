package dev.trunkline.core.phone;

/**
 * The holder's do not disturb and block list (docs/protocols/phone.md). Asked about each new call, text and
 * fax before the phone shows anything; a refused call or fax tells the sender "unavailable", never why, and a
 * refused text is acknowledged and dropped, so that no exchange keeps it and the sender learns nothing. Called under the
 * engine lock on any thread: it must only read data which does not change, and return at once.
 */
@FunctionalInterface
public interface CallFilter {
    enum Kind {
        CALL, TEXT, FAX
    }

    /** {@code from} is what the other side claims to be; {@code verified} whether that was proved. */
    boolean accepts(Kind kind, String from, boolean verified);
}
