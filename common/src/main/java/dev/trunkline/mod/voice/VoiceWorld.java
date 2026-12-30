package dev.trunkline.mod.voice;

import java.util.Map;
import java.util.UUID;

/** What the voice layer reads from the game, on the server thread. */
public interface VoiceWorld {
    /** {@code present} is false for dead players and spectators: they hold no device. */
    record Where(String dim, double x, double y, double z, boolean present) {
    }

    /** Every online player. */
    Map<UUID, Where> players();

    /** Whether the player's inventory holds the pocket computer with this id. */
    boolean carriesPocket(UUID player, int computerId);

    /** The server level of a dimension id, or null. */
    Object level(String dim);
}
