package dev.trunkline.core.fax;

import java.util.function.Consumer;

/**
 * Sending and receiving faxes for any telephone ({@code NetEngine.faxes()}), a fax machine or a cellphone.
 * Server thread only: the inbox and the outcomes are called from these methods or from the engine tick.
 */
public interface Faxes {
    /**
     * Takes the faxes of this telephone, which must exist. False if the fax port of the host is taken. Lasts
     * until {@link #detach} or the telephone goes.
     */
    boolean attach(int hostId, FaxInbox inbox);

    void detach(int hostId);

    /**
     * Sends a fax; {@code done} is called exactly once, unless this throws a {@code NetException} at once.
     * The telephone must have been attached.
     */
    void send(int hostId, String id, String target, FaxDocument document, long sentAt, Consumer<FaxResult> done);

    boolean sending(int hostId, String id);

    /** How many faxes a minute are taken from one address; the server's limit on sending one. */
    default void receivePerMinute(int perMinute) {
    }
}
