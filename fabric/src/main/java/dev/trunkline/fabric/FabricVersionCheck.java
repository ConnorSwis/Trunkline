package dev.trunkline.fabric;

import dev.trunkline.mod.TrunklineMod;
import dev.trunkline.mod.VersionCheck;
import net.fabricmc.fabric.api.event.Event;
import net.fabricmc.fabric.api.networking.v1.ServerConfigurationConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerConfigurationNetworking;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;

/** Fabric's side of {@link VersionCheck}. */
public final class FabricVersionCheck {
    private FabricVersionCheck() {
    }

    public static String version() {
        return FabricLoader.getInstance().getModContainer(TrunklineMod.ID)
                .map(mod -> mod.getMetadata().getVersion().getFriendlyString()).orElse("unknown");
    }

    static void register() {
        // Before Fabric's registry sync, whose complaint about unknown blocks says nothing of versions.
        ResourceLocation early = TrunklineMod.id(VersionCheck.CHANNEL);
        ServerConfigurationConnectionEvents.BEFORE_CONFIGURE.addPhaseOrdering(early, Event.DEFAULT_PHASE);
        ServerConfigurationConnectionEvents.BEFORE_CONFIGURE.register(early, (handler, server) -> {
            String theirs = ServerConfigurationNetworking.getSendable(handler).stream()
                    .filter(id -> id.getNamespace().equals(TrunklineMod.ID)
                            && id.getPath().startsWith(VersionCheck.FABRIC_PREFIX))
                    .map(id -> id.getPath().substring(VersionCheck.FABRIC_PREFIX.length())).findFirst().orElse(null);
            String refusal = VersionCheck.refusal(version(), theirs);
            if (refusal != null) handler.disconnect(Component.literal(refusal));
        });
    }
}
