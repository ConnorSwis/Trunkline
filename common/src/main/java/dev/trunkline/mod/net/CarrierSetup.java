package dev.trunkline.mod.net;

import dev.trunkline.core.engine.BackboneBudget;
import dev.trunkline.core.engine.NetEngine;
import dev.trunkline.mod.TrunklineConfig;
import dev.trunkline.mod.persist.StorageClass;
import dev.trunkline.mod.persist.WorldStore;
import net.minecraft.server.MinecraftServer;

/**
 * Hands the {@code network} settings to the engine when a world's network starts: backbone mode and budgets, and
 * the limits of agreements, leases and link counters.
 *
 * <p>Owner: carrier.
 */
public final class CarrierSetup {
    private CarrierSetup() {
    }

    /** Server thread, under the engine lock. */
    public static void apply(MinecraftServer server, NetEngine engine, TrunklineConfig config) {
        var network = config.network;
        engine.transit().attach(engine.linkStats(), engine::wallClock);
        engine.baseAccess().attach(engine.linkStats(), engine::wallClock);
        engine.transit().maxPerRouter(network.transitMax);
        engine.baseAccess().maxLeases(network.leasesPerBase);
        engine.linkStats().maxSubjects(network.statsSubjects);
        engine.registry().maxDomains = config.registry.maxDomains;
        engine.registry().delegatesMax = config.registry.delegatesMax;
        var store = WorldStore.get(server);
        engine.registry().space = () -> store == null || store.admits(StorageClass.OWNED_NEW);

        var budget = engine.backboneBudget();
        budget.limits(network.crossBytesPerTick, network.crossWorldBytesPerTick);
        var mode = mode(network.backbone, config.limits.backboneEnabled);
        budget.mode(mode);
        // The graph only knows the old switch.
        if (mode == BackboneBudget.Mode.OFF) config.limits.backboneEnabled = false;
    }

    /** The mode a setting means; {@code limits.backboneEnabled=false} still turns everything off. */
    static BackboneBudget.Mode mode(String setting, boolean enabled) {
        return !enabled || setting.equals("off") ? BackboneBudget.Mode.OFF : BackboneBudget.Mode.LIMITED;
    }
}
