package dev.trunkline.mod.voice;

import dev.trunkline.core.graph.NodePos;
import java.util.UUID;

/** What the voice layer needs from a running voice mod. Contains no voice mod types. */
public interface VoiceBackend {
    /** Whether the player's voice chat is connected and not switched off. */
    boolean connected(UUID player);

    /**
     * A new audio source at a block, with a channel id of its own, that plays the voice of {@code remote} to
     * the players who do not already hear that person directly. {@code level} is the server level from
     * {@link VoiceWorld#level}. Null if it cannot be created.
     */
    Object openSpeaker(Object level, NodePos block, UUID remote);
}
