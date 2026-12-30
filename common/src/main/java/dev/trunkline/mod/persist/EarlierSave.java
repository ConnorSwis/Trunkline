package dev.trunkline.mod.persist;

import dev.trunkline.core.persist.Migrations;
import dev.trunkline.mod.TrunklineMod;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

/**
 * Says that the world holds a network or phone save of an earlier version, which is left as it is: once in the log,
 * and once to each operator who is online. Server thread.
 */
public final class EarlierSave {
    private static final int TICKS = 20;

    private boolean found;
    private final Set<UUID> told = new HashSet<>();

    private EarlierSave() {
    }

    private static EarlierSave of(WorldStore store) {
        return store.attachment("earlier-save", EarlierSave::new);
    }

    /** An earlier save was met while reading for this world. */
    public static void found(WorldStore store) {
        var state = of(store);
        if (!state.found) TrunklineMod.LOG.error("Trunkline: {}", Migrations.EARLIER);
        state.found = true;
    }

    /** Tells those of {@code players} who are operators and have not heard it. */
    public static void tell(WorldStore store, List<ServerPlayer> players) {
        var state = of(store);
        if (!state.found) return;
        for (var player : players) {
            if (player.hasPermissions(2) && state.told.add(player.getUUID())) {
                player.sendSystemMessage(Component.translatable("message.trunkline.earlier_save")
                        .withStyle(ChatFormatting.RED));
            }
        }
    }

    public static void serverTick(MinecraftServer server) {
        if (server.getTickCount() % TICKS == 0) tell(WorldStore.get(server), server.getPlayerList().getPlayers());
    }
}
