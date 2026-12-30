package dev.trunkline.fabric.client;

import dev.trunkline.fabric.FabricVersionCheck;
import dev.trunkline.mod.TrunklineMod;
import dev.trunkline.mod.VersionCheck;
import net.fabricmc.fabric.api.client.networking.v1.ClientConfigurationNetworking;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/** Declares the client's version to a server it joins. Nothing is ever sent on the channel. */
final class FabricClientVersionCheck {
    private record Mine() implements CustomPacketPayload {
        static final Type<Mine> TYPE = new Type<>(TrunklineMod.id(
                VersionCheck.FABRIC_PREFIX + VersionCheck.inChannel(FabricVersionCheck.version())));

        @Override
        public Type<Mine> type() {
            return TYPE;
        }
    }

    private FabricClientVersionCheck() {
    }

    static void register() {
        PayloadTypeRegistry.configurationS2C().register(Mine.TYPE,
                StreamCodec.<FriendlyByteBuf, Mine>unit(new Mine()));
        ClientConfigurationNetworking.registerGlobalReceiver(Mine.TYPE, (payload, context) -> {
        });
    }
}
