package dev.trunkline.neoforge;

import dev.trunkline.mod.TrunklineMod;
import dev.trunkline.mod.VersionCheck;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.network.event.RegisterConfigurationTasksEvent;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;

/**
 * NeoForge's side of {@link VersionCheck}. NeoForge itself turns away a client whose channel has another version,
 * and names both; a client without the channel is told here.
 */
final class NeoForgeVersionCheck {
    private record Mine() implements CustomPacketPayload {
        static final Type<Mine> TYPE = new Type<>(TrunklineMod.id(VersionCheck.CHANNEL));

        @Override
        public Type<Mine> type() {
            return TYPE;
        }
    }

    private NeoForgeVersionCheck() {
    }

    private static String version() {
        return ModList.get().getModContainerById(TrunklineMod.ID)
                .map(mod -> mod.getModInfo().getVersion().toString()).orElse("unknown");
    }

    static void register(IEventBus modBus) {
        modBus.addListener((RegisterPayloadHandlersEvent event) -> event.registrar(version()).optional()
                .configurationToClient(Mine.TYPE, StreamCodec.<FriendlyByteBuf, Mine>unit(new Mine()),
                        (payload, context) -> {
                        }));
        modBus.addListener((RegisterConfigurationTasksEvent event) -> {
            var listener = event.getListener();
            if (!listener.hasChannel(Mine.TYPE)) {
                listener.disconnect(Component.literal(VersionCheck.refusal(version(), null)));
            }
        });
    }
}
