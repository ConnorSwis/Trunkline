package dev.trunkline.mod.cell;

import java.util.UUID;

/**
 * A snapshot of one phone for its screen. {@code number} is null until it has one; {@code online} means it has
 * a network address; {@code kind} of the network is "ap", "tower" or null; {@code signal} is 0..4 (0: no network); {@code signup} is null, "pending" or the error
 * code of the last attempt; {@code call} is null when no call is going on or just ended. {@code revision}
 * changes whenever contacts, recents, messages, bookmarks or the web page changed.
 */
public record CellState(UUID phone, String number, String domain, String exchange, boolean registered,
        boolean online, String address, String network, String kind, int signal, String carrier, int unread, Call call,
        String signup, PhoneData.Settings settings, long revision) {
    /**
     * {@code state} is a {@code PhoneState} code. {@code consented} is whether this side's microphone is open;
     * if not while the call is not ringing in, offer "resume". {@code voice}: ready, no_voice_mod or
     * disconnected.
     */
    public record Call(String state, String callId, String peer, String peerName, String peerAddress,
            boolean outgoing, boolean muted, boolean speaker, boolean consented, int seconds, String voice,
            String reason, boolean verified) {
    }
}
