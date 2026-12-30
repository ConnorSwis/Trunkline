package dev.trunkline.mod.cell;

import dev.trunkline.mod.TrunklineMod;
import net.minecraft.server.MinecraftServer;

/** Runs the cellphones each server tick. Driven by {@code Lifecycle}. */
public final class CellMod {
    private CellMod() {
    }

    /** Call after the network's own tick. */
    public static void serverTick() {
        var service = CellService.current();
        if (service == null) return;
        try {
            service.tick();
        } catch (RuntimeException e) {
            TrunklineMod.LOG.error("The cellphone tick failed", e);
        }
    }

    public static void serverStopped(MinecraftServer server) {
        CellService.stopped(server);
    }
}
