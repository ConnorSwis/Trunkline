package dev.trunkline.neoforge.client;

import dev.trunkline.client.Accents;
import dev.trunkline.client.ClientLifecycle;
import dev.trunkline.client.config.ConfigScreen;
import dev.trunkline.mod.TrunklineMod;
import dev.trunkline.platform.ClientPlatform;
import net.minecraft.client.renderer.ItemBlockRenderTypes;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent;
import net.neoforged.neoforge.client.event.RegisterColorHandlersEvent;
import net.neoforged.neoforge.client.gui.IConfigScreenFactory;
import net.neoforged.neoforge.common.NeoForge;

/** NeoForge's client entry point. */
@Mod(value = TrunklineMod.ID, dist = Dist.CLIENT)
public final class TrunklineNeoForgeClient {
    public TrunklineNeoForgeClient(IEventBus modBus, ModContainer container) {
        // The Config button of the mods list.
        container.registerExtensionPoint(IConfigScreenFactory.class, (mod, parent) -> new ConfigScreen(parent));
        ClientPlatform.bind(new NeoForgeClientPlatform());
        NeoForgeClientPayloads.register();
        NeoForgeLampModels.register(modBus);
        NeoForgeCableModels.register(modBus);
        NeoForgeClientEvents.register(modBus, NeoForge.EVENT_BUS);
        modBus.addListener((FMLClientSetupEvent event) -> event.enqueueWork(ClientLifecycle::setup));
        // The tinted parts of the models, and their cut-outs.
        modBus.addListener((RegisterColorHandlersEvent.Block event) ->
                event.register(Accents::block, Accents.blocks().toArray(Block[]::new)));
        modBus.addListener((RegisterColorHandlersEvent.Item event) ->
                event.register(Accents::item,
                        Accents.items().stream().map(ItemStack::getItem).toArray(Item[]::new)));
        modBus.addListener((FMLClientSetupEvent event) -> event.enqueueWork(() -> Accents.blocks()
                .forEach(block -> ItemBlockRenderTypes.setRenderLayer(block, RenderType.cutout()))));
    }
}
