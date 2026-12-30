package dev.trunkline.mod.voice;

import dev.trunkline.core.graph.NodePos;
import java.util.UUID;

/**
 * What gameplay tells the voice layer: which player is the person on which telephone. Audio is relayed only
 * for a telephone that the core lists as ACTIVE and consented AND that has a player picked up here; this
 * interface cannot grant consent. All methods are for the server thread. Safe to call without a voice mod.
 */
public interface VoiceBridge {
    /** How far from a phone block its handset stays usable, in blocks. */
    double HANDSET_RANGE = 8;

    /**
     * Call right after {@code Phones.answer}, {@code confirm} or {@code dial(.., true)} succeeded for a native
     * action of {@code player}. {@code phoneBlock} is the phone block, or null for the phone of a pocket
     * computer that the player is carrying.
     *
     * @return false if that call is not consented on this phone, or the player does not have the device (too far
     *         from the block, other dimension, not carrying the pocket computer, dead, spectator, offline)
     */
    boolean pickUp(int hostId, String callId, UUID player, NodePos phoneBlock);

    /**
     * Plays the other side at the phone block instead of into the holder's ears.
     *
     * @return false unless {@code player} is the one who picked up this phone block
     */
    boolean setSpeaker(int hostId, UUID player, boolean on);

    boolean speaker(int hostId);

    /** Takes the player off this telephone without ending the call; audio stops at once. */
    void release(int hostId);

    /** Whether this player can currently speak and hear over a voice mod. */
    default boolean hasVoice(UUID player) {
        return false;
    }

    /** The bridge of the running server; one that refuses everything if there is none. */
    static VoiceBridge get() {
        var service = VoiceMod.service();
        return service != null ? service : NONE;
    }

    VoiceBridge NONE = new VoiceBridge() {
        @Override
        public boolean pickUp(int hostId, String callId, UUID player, NodePos phoneBlock) {
            return false;
        }

        @Override
        public boolean setSpeaker(int hostId, UUID player, boolean on) {
            return false;
        }

        @Override
        public boolean speaker(int hostId) {
            return false;
        }

        @Override
        public void release(int hostId) {
        }
    };
}
