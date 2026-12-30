package dev.trunkline.neoforge;

import dev.trunkline.mod.Payloads;
import dev.trunkline.platform.PayloadSink;
import java.util.HashMap;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;

/**
 * NeoForge's PayloadSink over Payloads.register. NeoForge wants a handler for a clientbound payload when it is
 * registered, on a dedicated server too: that handler looks in a table which only the client fills, so nothing
 * here names a client class.
 */
public final class NeoForgePayloads implements PayloadSink {
    private static final Map<CustomPacketPayload.Type<?>, Consumer<CustomPacketPayload>> CLIENT = new HashMap<>();

    private final PayloadRegistrar registrar;

    private NeoForgePayloads(PayloadRegistrar registrar) {
        this.registrar = registrar;
    }

    static void register(IEventBus modBus) {
        // Optional as on Fabric: a side without a payload is not refused, and canSend says so.
        modBus.addListener((RegisterPayloadHandlersEvent event) ->
                Payloads.register(new NeoForgePayloads(event.registrar("1").optional())));
    }

    /** The client's handler of a clientbound payload; it runs on the client thread. */
    @SuppressWarnings("unchecked")
    public static <T extends CustomPacketPayload> void onClient(CustomPacketPayload.Type<T> type, Consumer<T> handler) {
        CLIENT.put(type, payload -> handler.accept((T) payload));
    }

    @Override
    public <T extends CustomPacketPayload> void toClient(CustomPacketPayload.Type<T> type,
            StreamCodec<? super RegistryFriendlyByteBuf, T> codec) {
        // Handlers run on the main thread unless the registrar says otherwise.
        registrar.playToClient(type, codec, (payload, context) -> {
            var handler = CLIENT.get(type);
            if (handler != null) handler.accept(payload);
        });
    }

    @Override
    public <T extends CustomPacketPayload> void toServer(CustomPacketPayload.Type<T> type,
            StreamCodec<? super RegistryFriendlyByteBuf, T> codec, BiConsumer<T, ServerPlayer> handler) {
        registrar.playToServer(type, codec,
                (payload, context) -> handler.accept(payload, (ServerPlayer) context.player()));
    }
}
