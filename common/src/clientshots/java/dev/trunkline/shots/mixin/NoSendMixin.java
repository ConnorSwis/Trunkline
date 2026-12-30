package dev.trunkline.shots.mixin;

import net.minecraft.client.multiplayer.ClientCommonPacketListenerImpl;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.common.ServerboundCustomPayloadPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * The screen tour shows screens filled with made-up views and presses every control on them: nothing of that may
 * reach a server. Only active with {@code -Dtrunkline.tour}. It holds the packet at the connection, which both
 * loaders' ways of sending a payload go through.
 */
@Mixin(ClientCommonPacketListenerImpl.class)
public abstract class NoSendMixin {
    @Inject(method = "send(Lnet/minecraft/network/protocol/Packet;)V", at = @At("HEAD"), cancellable = true)
    private void trunkline$hold(Packet<?> packet, CallbackInfo info) {
        if (System.getProperty("trunkline.tour") != null && packet instanceof ServerboundCustomPayloadPacket custom
                && custom.payload().type().id().getNamespace().equals("trunkline")) {
            info.cancel();
        }
    }
}
