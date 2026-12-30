package dev.trunkline.core.phone;

import dev.trunkline.core.addr.Ip4;
import java.util.List;

/**
 * One connection of a telephone ({@link Phones#calls}). A phone has at most two of its own (one in front, one
 * held or waiting), or hosts a conference of at most seven. Every action names a {@code callId}.
 *
 * <p>{@code held}: this side put it on hold. {@code heldByPeer}: the other side did. Neither carries audio.
 * {@code waiting}: a second caller ringing while another call is up. {@code conference}: part of a conference;
 * {@code hosting} says this phone is its host and may remove the member. {@code members} is who else is in the
 * conference (show it as literal text). {@code queued} and {@code menu} are what an exchange shows before an
 * answer. {@code transfer} is how a transfer this phone asked for stands: null, "offered", "connecting",
 * "refused", "failed" or "expired". {@code congested}: a link on the way has not had room for the call for a while.
 */
public record CallInfo(String callId, PhoneState state, String peer, Ip4 peerAddress, String direction,
        boolean verified, boolean consented, boolean awaitingConsent, boolean held, boolean heldByPeer,
        boolean waiting, boolean conference, boolean hosting, List<Member> members, Queued queued, Menu menu,
        String transfer, boolean congested) {
    public CallInfo {
        members = members == null ? List.of() : List.copyOf(members);
    }

    /** Somebody else in a conference, as its host knows them. */
    public record Member(String name, boolean verified) {
    }

    /** Waiting in an exchange's queue. */
    public record Queued(int position, String text) {
    }

    /** An exchange's menu; answer with {@link Phones#digit}. */
    public record Menu(String text, List<Option> options) {
        public Menu {
            options = List.copyOf(options);
        }

        /** {@code digit} is one of "0".."9". */
        public record Option(String digit, String label) {
        }
    }
}
