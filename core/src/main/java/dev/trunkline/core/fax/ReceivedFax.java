package dev.trunkline.core.fax;

/** A fax which arrived whole. {@code verified}: a signature of the sender's exchange proves who sent it. */
public record ReceivedFax(String id, String from, String to, FaxDocument document, long sentAt, long receivedAt,
        boolean verified) {
}
