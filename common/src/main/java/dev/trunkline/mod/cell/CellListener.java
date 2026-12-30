package dev.trunkline.mod.cell;

import java.util.UUID;
import net.minecraft.server.level.ServerPlayer;

/** What the screen layer is told. All calls are on the server thread, about the player holding the phone. */
public interface CellListener {
    /** The player used the phone: show its screen. */
    default void open(ServerPlayer player, UUID phone) {
    }

    /** Something in {@link CellService#state} changed (also new messages, delivery, page loaded). */
    default void changed(ServerPlayer player, UUID phone) {
    }

    /**
     * A call started ringing ({@code ringing}) or stopped ringing: show or remove the banner. {@code caller} is the
     * contact name if there is one, else the number; never a name the caller chose for itself.
     */
    default void ringing(ServerPlayer player, UUID phone, String callId, String caller, boolean ringing) {
    }

    /** As above; {@code kind} is "call", "waiting" or "offer" (then {@code callId} is the offer's id). */
    default void ringing(ServerPlayer player, UUID phone, String callId, String caller, boolean ringing,
            String kind) {
        ringing(player, phone, callId, caller, ringing);
    }

    /** A line about a call: "missed" or "declined" ({@code peer} can be texted), or "joined" (a conference). */
    default void told(ServerPlayer player, UUID phone, String kind, String who, String peer) {
    }

    /**
     * A text message arrived. {@code from} is the contact name if there is one, else the number.
     */
    default void message(ServerPlayer player, UUID phone, String from, String text) {
    }

    /** As {@link #message(ServerPlayer, UUID, String, String)}, naming the conversation it went into. */
    default void message(ServerPlayer player, UUID phone, String peer, String from, String text) {
        message(player, phone, from, text);
    }

    /** As above, saying whether the sender's exchange proved who it is. */
    default void message(ServerPlayer player, UUID phone, String peer, String from, String text, boolean verified) {
        message(player, phone, peer, from, text);
    }

    /** The saved password of the network {@code ssid} stopped working. Told once. */
    default void passwordChanged(ServerPlayer player, UUID phone, String ssid) {
    }

}
