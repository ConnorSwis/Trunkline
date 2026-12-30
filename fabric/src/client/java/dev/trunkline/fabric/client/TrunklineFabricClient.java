package dev.trunkline.fabric.client;

import dev.trunkline.client.Accents;
import dev.trunkline.client.ClientLifecycle;
import dev.trunkline.client.SodiumCheck;
import dev.trunkline.mod.TrunklineMod;
import dev.trunkline.platform.ClientPlatform;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.blockrenderlayer.v1.BlockRenderLayerMap;
import net.fabricmc.fabric.api.client.rendering.v1.ColorProviderRegistry;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;

/** Fabric's client entry point. */
public final class TrunklineFabricClient implements ClientModInitializer {
    @Override
    public void onInitializeClient() {
        requireOwo();
        ClientPlatform.bind(new FabricClientPlatform());
        ClientLifecycle.setup();
        FabricClientPayloads.register();
        FabricClientVersionCheck.register();
        FabricLampModels.register();
        FabricCableModels.register();
        colours();
        FabricClientEvents.register();
        warnAboutOldSodium();
    }

    /** The tinted parts of the models, and their cut-outs. */
    private static void colours() {
        var blocks = Accents.blocks().toArray(Block[]::new);
        ColorProviderRegistry.BLOCK.register(Accents::block, blocks);
        ColorProviderRegistry.ITEM.register(Accents::item,
                Accents.items().stream().map(ItemStack::getItem).toArray(Item[]::new));
        BlockRenderLayerMap.INSTANCE.putBlocks(RenderType.cutout(), blocks);
    }

    /**
     * The screens are drawn with owo-lib. fabric.mod.json cannot require a mod on the client only (a dedicated
     * server does without it), so the client says so at start instead of failing when a screen first opens.
     */
    private static void requireOwo() {
        if (!FabricLoader.getInstance().isModLoaded("owo")) {
            throw new IllegalStateException("Trunkline needs owo-lib (0.12.15 or newer) on the client."
                    + " Install owo-lib from Modrinth and start the game again.");
        }
    }

    /** Once, at start: this pair of renderers draws the world without the cables, and says nothing itself. */
    private static void warnAboutOldSodium() {
        var loader = FabricLoader.getInstance();
        var sodium = loader.getModContainer("sodium").map(m -> m.getMetadata().getVersion().getFriendlyString());
        if (sodium.isPresent() && SodiumCheck.needsIndium(sodium.get()) && !loader.isModLoaded("indium")) {
            TrunklineMod.LOG.warn("Sodium {} without Indium: patch cables and the plugs on cables will not be drawn."
                    + " Add Indium, or use Sodium 0.6 or newer.", sodium.get());
        }
    }
}
