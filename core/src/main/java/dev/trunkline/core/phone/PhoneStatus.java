package dev.trunkline.core.phone;

import dev.trunkline.core.addr.Ip4;

/**
 * A snapshot of one telephone. {@code direction} is "out" or "in". {@code peer} is the identity the other side
 * claims or was dialled as (not verified); {@code peerAddress} is where its packets really come from, or null
 * while it is being looked up. {@code consented} is this side's human consent; {@code awaitingConsent} means a
 * native human action is still needed. {@code verified} means the caller's exchange proved, with its domain's
 * certificate, that {@code peer} is who it says (commerce.md section 7).
 */
public record PhoneStatus(PhoneState state, String callId, String peer, Ip4 peerAddress, String direction,
        boolean registered, boolean muted, boolean consented, boolean awaitingConsent, String reason,
        boolean verified) {
    /** A status with nothing proved about the other side. */
    public PhoneStatus(PhoneState state, String callId, String peer, Ip4 peerAddress, String direction,
            boolean registered, boolean muted, boolean consented, boolean awaitingConsent, String reason) {
        this(state, callId, peer, peerAddress, direction, registered, muted, consented, awaitingConsent, reason, false);
    }
}
