package dev.trunkline.core.phone;

import dev.trunkline.core.addr.Ip4;
import dev.trunkline.core.graph.NodePos;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.IntFunction;

/**
 * The telephones of one server ({@code NetEngine.phones()}). A telephone is addressed by the id of its host: a
 * computer id, or the negative id of a phone block ({@link #hostId}). Every method takes the engine lock and
 * never blocks. {@code answer}, {@code confirm} and {@code dial(.., true)} grant consent and must only be
 * called for a native human action; no Lua function reaches them.
 */
public interface Phones {
    /** Host ids from here up belong to handheld phones, not computers (which count up from 0). */
    int HANDHELD_HOSTS = 1 << 30;

    /**
     * The host of the phone block at {@code pos}, starting its telephone if it is not running yet. Call it
     * when a phone block is placed or loaded, so that it can be rung.
     */
    int hostId(NodePos pos);

    /**
     * Sets or (null) clears a phone's number. Phone block settings are saved with the world; a computer's last
     * until it stops.
     */
    void configure(int hostId, PhoneConfig config);

    /** Null if not configured. */
    PhoneConfig config(int hostId);

    PhoneStatus status(int hostId);

    /** Whether the answered call of {@code from} to the telephone {@code to} still has a way through the network. */
    boolean reaches(int from, int to, String callId);

    String dial(int hostId, String target, boolean byHuman);

    boolean answer(int hostId, String callId);

    boolean decline(int hostId, String callId);

    boolean confirm(int hostId, String callId);

    void revokeConsent(int hostId, String callId);

    void hangup(int hostId);

    /** A person muted or unmuted (a native action); only this can clear a person's mute. */
    void mute(int hostId, boolean muted);

    /** A program muted or unmuted. It cannot undo a person's mute. */
    void programMute(int hostId, boolean muted);

    List<ActiveCall> activeCalls();

    /**
     * The signed SIM pass of the last registration reply, or "" (internet contract section 8). Not verified
     * here.
     */
    default String pass(int hostId) {
        return "";
    }

    /**
     * The SIM whose number the phone registers, sent to the exchange with register and sign-up; "" for none. At
     * most 64 printable characters. A change registers again.
     */
    default void sim(int hostId, String simId) {
    }

    void observe(PhoneObserver observer);

    /**
     * Starts the telephone of a computer host and hands its text messages to {@code inbox}. Without this a
     * phone refuses messages. Lasts until the host stops. The inbox is called after the lock is released, on
     * any thread.
     */
    void receiveMessages(int hostId, Consumer<PhoneMessage> inbox);

    /**
     * Sends a text message; see {@link PhoneEndpoint#sendMessage}. {@code outcome} is called once, after the
     * lock is released, on any thread. Failures known at once throw instead.
     */
    void sendMessage(int hostId, String id, String target, String text, long sentAt, Consumer<PhoneReply> outcome);

    /** Asks an exchange for a number; see {@link PhoneEndpoint#signUp}. Returns the request id. */
    String signUp(int hostId, String exchange, SignupRequest request, Consumer<PhoneReply> outcome);

    /** The voice layer reports "ready", "no_voice_mod" or "disconnected" for a host. */
    void voiceStatus(IntFunction<String> provider);

    String voiceStatusOf(int hostId);

    // ---- several calls on one phone (docs/protocols/phone.md) ----
    // "native only": call it for a native human action by the person holding that phone, never from Lua or an
    // exchange. After answer, resume, swap, conference, invite or connect, tell the voice layer with
    // VoiceBridge.pickUp for the call id, as after dial or answer.

    /** Sets or (null) removes the holder's do not disturb and block list. Not saved by the core. */
    default void screen(int hostId, CallFilter filter) {
    }

    /** Every connection of this phone; {@link #status} keeps describing the one in front. */
    default List<CallInfo> calls(int hostId) {
        return List.of();
    }

    /** Questions waiting for the person (Connect or Stay). */
    default List<CallOffer> offers(int hostId) {
        return List.of();
    }

    default boolean hold(int hostId, String callId) {
        return false;
    }

    /** Native only. Takes a held call to the front; the one in front is held. */
    default boolean resume(int hostId, String callId) {
        return false;
    }

    /** Native only. Holds the call in front and resumes the held one. */
    default boolean swap(int hostId) {
        return false;
    }

    /** Native only. Answers a ringing or waiting call. */
    default boolean answer(int hostId, String callId, AnswerMode mode) {
        return false;
    }

    /** Ends, cancels or declines one call. In a conference this host runs, the member is removed. */
    default boolean hangup(int hostId, String callId) {
        return false;
    }

    /** Ends everything: the device is gone. {@link #hangup(int)} only ends the call in front. */
    default void hangupAll(int hostId) {
    }

    /** Withdraws consent from every call: the phone changed hands. */
    default void revokeAllConsent(int hostId) {
    }

    /** Native only. Asks the other side of {@code callId} to call {@code target} instead; holds the call. */
    default boolean transfer(int hostId, String callId, String target) {
        return false;
    }

    /** Native only. Asks the other side of {@code callId} to connect to whoever is on {@code otherCallId}. */
    default boolean transferTo(int hostId, String callId, String otherCallId) {
        return false;
    }

    /** Native only. Takes an offer; returns the id of the new connection, or null if it is gone or no room. */
    default String connect(int hostId, String offerId) {
        return null;
    }

    /** Native only ("Stay"). */
    default boolean refuseOffer(int hostId, String offerId) {
        return false;
    }

    /** Native only. Joins this phone's answered calls into a conference (or adds them to the running one). */
    default boolean conference(int hostId) {
        return false;
    }

    /** Native only. Calls {@code target} into the conference; returns the call id, or null. */
    default String invite(int hostId, String target) {
        return null;
    }

    /** The host removes a member of its conference. */
    default boolean removeMember(int hostId, String callId) {
        return false;
    }

    /** Answers an exchange's menu with "0".."9". */
    default boolean digit(int hostId, String callId, String digit) {
        return false;
    }

    /** Sets or (null) clears the forward asked for at registration. Not saved by the core. */
    default void setForward(int hostId, Forward forward) {
    }

    /** The forward the exchange confirmed, or null. */
    default Forward confirmedForward(int hostId) {
        return null;
    }

    /** Receives fax datagrams of this host's phone; null removes it. */
    default void faxListener(int hostId, FaxListener listener) {
    }

    /** Sends a {@code FAX} datagram (or a response to one) from the signalling port. Null, or an error code. */
    default String sendFax(int hostId, Ip4 to, int port, byte[] data) {
        return "unsupported";
    }

    /** Pairs of conference members who may hear each other now; host-member pairs are in {@link #activeCalls}. */
    default List<ConferenceLink> conferenceLinks() {
        return List.of();
    }

    /**
     * What dialling {@code target} from this telephone would ring: without an exchange, a bare number of a
     * telephone nearby becomes its address; anything else is returned as it is.
     */
    default String nearbyTarget(int hostId, String target) {
        return target;
    }
}
