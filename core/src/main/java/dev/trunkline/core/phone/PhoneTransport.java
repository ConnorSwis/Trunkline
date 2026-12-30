package dev.trunkline.core.phone;

import dev.trunkline.core.addr.Ip4;
import java.util.List;
import java.util.Random;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Everything a {@link PhoneEndpoint} needs from the outside. The engine implements it over a
 * {@code HostStack}; tests implement it over a simulated network.
 */
public interface PhoneTransport {
    /** Time in ticks of 50 ms. */
    long now();

    Random random();

    /** Sends a signalling datagram from the phone's port. Returns null, or the Lua error code of a local failure. */
    String send(Ip4 to, int port, byte[] data);

    /** Sends a query to port 53 from the phone's resolver port. */
    void sendDns(Ip4 server, byte[] data);

    /** The phone's own address, or null while it has none. */
    Ip4 localAddress();

    List<Ip4> dnsServers();

    /** Whether the password may be hashed this often now. */
    boolean allowHash(int iterations);

    /**
     * Runs {@code work} (signature checks) away from the engine lock, then {@code done} with its result under it.
     * The default runs both at once, for tests.
     */
    default void offLock(Supplier<Boolean> work, Consumer<Boolean> done) {
        done.accept(work.get());
    }

    /** Wall-clock time in milliseconds, which signed statements are dated by. */
    default long epochMillis() {
        return System.currentTimeMillis();
    }

    /** The status changed. */
    void changed(PhoneStatus status);

    /** Whether a new call, text or fax from {@code from} may reach the phone; see {@link CallFilter}. */
    default boolean accepts(CallFilter.Kind kind, String from, boolean verified) {
        return true;
    }

    /** Whether something stores the text messages of this phone; if not, senders are told it cannot. */
    default boolean acceptsMessages() {
        return false;
    }

    /** A text message arrived (never the same one twice within a few minutes). */
    default void message(PhoneMessage message) {
    }

    /** A message or sign-up of this phone was answered, or failed. */
    default void reply(PhoneReply reply) {
    }

    /** {@link PhoneEndpoint#calls} changed. */
    default void callsChanged(java.util.List<CallInfo> calls) {
    }

    default void queued(String callId, CallInfo.Queued queued) {
    }

    default void menu(String callId, CallInfo.Menu menu) {
    }

    default void offer(CallOffer offer) {
    }

    default void members(String callId, java.util.List<CallInfo.Member> members, String announce) {
    }

    /** A fax datagram arrived at the signalling port. */
    default void fax(Ip4 from, int port, byte[] data) {
    }
}
