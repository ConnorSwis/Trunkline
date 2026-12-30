package dev.trunkline.core.fax;

/** Whatever takes the faxes of one telephone. Called with the engine lock held. */
public interface FaxInbox {
    /** Null to take a fax from this sender, or why not: {@code blocked}, {@code full} or {@code busy}. */
    String admit(String from, boolean verified);

    /** The {@link FaxDocument#hash} of the fax stored under this sender and id, or null. */
    String stored(String from, String id);

    /** Keeps the fax for good before returning true; false if it could not (the sender is told "full"). */
    boolean store(ReceivedFax fax);
}
