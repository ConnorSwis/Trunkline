package dev.trunkline.fabric.client;

import dev.trunkline.client.LightModels;
import java.util.function.Supplier;
import net.fabricmc.fabric.api.client.model.loading.v1.ModelLoadingPlugin;
import net.fabricmc.fabric.api.renderer.v1.RendererAccess;
import net.fabricmc.fabric.api.renderer.v1.material.BlendMode;
import net.fabricmc.fabric.api.renderer.v1.material.RenderMaterial;
import net.fabricmc.fabric.api.renderer.v1.model.ForwardingBakedModel;
import net.fabricmc.fabric.api.renderer.v1.render.RenderContext;
import net.fabricmc.fabric.api.util.TriState;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.core.BlockPos;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.BlockAndTintGetter;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Makes the lit lamps ({@link LightModels}) full bright, so that they read in the dark.
 * This is Fabric's renderer API, which Indigo and Sodium 0.6 implement; without a renderer the lamps are lit like
 * any other face.
 */
public final class FabricLampModels {
    private FabricLampModels() {
    }

    public static void register() {
        ModelLoadingPlugin.register(plugin -> plugin.modifyModelAfterBake().register((model, context) -> {
            var id = context.resourceId();
            if (model == null || id == null || !LightModels.lit(id)) {
                return model;
            }
            var renderer = RendererAccess.INSTANCE.getRenderer();
            if (renderer == null) return model;
            return new Lamp(model, renderer.materialFinder().blendMode(BlendMode.CUTOUT).emissive(true)
                    .disableDiffuse(true).ambientOcclusion(TriState.FALSE).find());
        }));
    }

    private static final class Lamp extends ForwardingBakedModel {
        private final RenderMaterial material;

        Lamp(BakedModel model, RenderMaterial material) {
            this.wrapped = model;
            this.material = material;
        }

        @Override
        public boolean isVanillaAdapter() {
            return false;
        }

        @Override
        public void emitBlockQuads(BlockAndTintGetter level, BlockState state, BlockPos pos,
                Supplier<RandomSource> random, RenderContext context) {
            context.pushTransform(quad -> {
                quad.material(material);
                return true;
            });
            super.emitBlockQuads(level, state, pos, random, context);
            context.popTransform();
        }
    }
}
