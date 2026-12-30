package dev.trunkline.core.phone;

import dev.trunkline.core.graph.NodePos;
import java.util.List;

/** Told about status changes, after the engine lock is released, possibly from any thread. */
@FunctionalInterface
public interface PhoneObserver {
    /** {@code phone} is null for a computer's own phone. */
    void changed(int hostId, NodePos phone, PhoneStatus status);

    /** Something in {@link Phones#calls} changed (also when the status above did not). */
    default void callsChanged(int hostId, NodePos phone, List<CallInfo> calls) {
    }

    /** An exchange put the call {@code callId} in a queue, or moved it up. */
    default void queued(int hostId, NodePos phone, String callId, CallInfo.Queued queued) {
    }

    /** An exchange offers a menu on the call {@code callId}. */
    default void menu(int hostId, NodePos phone, String callId, CallInfo.Menu menu) {
    }

    /** A new question for the person: Connect or Stay. */
    default void offer(int hostId, NodePos phone, CallOffer offer) {
    }

    /**
     * The members of the conference of call {@code callId} changed. Play a sound and show {@code announce}
     * (literal text, may be null): audio with a newcomer starts a second later at the earliest.
     */
    default void members(int hostId, NodePos phone, String callId, List<CallInfo.Member> members, String announce) {
    }
}
