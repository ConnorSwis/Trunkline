package dev.trunkline.fabric.client;

import dev.trunkline.client.model.CableMesh;
import dev.trunkline.mod.block.CableShapes;
import java.util.EnumMap;
import java.util.function.Supplier;
import net.fabricmc.fabric.api.client.model.loading.v1.ModelLoadingPlugin;
import net.fabricmc.fabric.api.renderer.v1.RendererAccess;
import net.fabricmc.fabric.api.renderer.v1.material.RenderMaterial;
import net.fabricmc.fabric.api.renderer.v1.mesh.QuadEmitter;
import net.fabricmc.fabric.api.renderer.v1.model.FabricBakedModel;
import net.fabricmc.fabric.api.renderer.v1.model.ForwardingBakedModel;
import net.fabricmc.fabric.api.renderer.v1.render.RenderContext;
import net.fabricmc.fabric.api.util.TriState;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.client.resources.model.Material;
import net.minecraft.core.BlockPos;
import net.minecraft.util.RandomSource;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.level.BlockAndTintGetter;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Adds to the cables' models what depends on the neighbours ({@link CableMesh}), through Fabric's renderer
 * API, so that the block states stay small. A chunk is rebuilt when a neighbour changes, so it stays right.
 */
public final class FabricCableModels {
    private FabricCableModels() {
    }

    public static void register() {
        ModelLoadingPlugin.register(context -> context.modifyModelAfterBake().register((model, bake) -> {
            var id = bake.topLevelId();
            if (model == null || id == null || !CableMesh.isCableModel(id.id(), id.getVariant())) {
                return model;
            }
            var sprites = new EnumMap<CableShapes.Skin, TextureAtlasSprite>(CableShapes.Skin.class);
            for (var skin : CableShapes.Skin.values()) {
                sprites.put(skin, bake.textureGetter().apply(new Material(InventoryMenu.BLOCK_ATLAS,
                        id.id().withPath(CableMesh.texture(skin)))));
            }
            return new Model(model, sprites);
        }));
    }

    private static final class Model extends ForwardingBakedModel {
        private final EnumMap<CableShapes.Skin, TextureAtlasSprite> sprites;

        Model(BakedModel wrapped, EnumMap<CableShapes.Skin, TextureAtlasSprite> sprites) {
            this.wrapped = wrapped;
            this.sprites = sprites;
        }

        @Override
        public boolean isVanillaAdapter() {
            return false;
        }

        @Override
        public void emitBlockQuads(BlockAndTintGetter level, BlockState state, BlockPos pos,
                Supplier<RandomSource> random, RenderContext context) {
            ((FabricBakedModel) wrapped).emitBlockQuads(level, state, pos, random, context);
            var quads = CableMesh.of(CableMesh.drawing(level, pos, state));
            if (quads.isEmpty()) return;
            var renderer = RendererAccess.INSTANCE.getRenderer();
            var material = renderer.materialFinder().ambientOcclusion(TriState.FALSE).find();
            var emitter = context.getEmitter();
            for (var quad : quads) quad(emitter, material, quad);
        }

        private void quad(QuadEmitter emitter, RenderMaterial material, CableMesh.Quad quad) {
            var sprite = sprites.get(quad.skin());
            for (int i = 0; i < 4; i++) {
                emitter.pos(i, quad.x(i), quad.y(i), quad.z(i));
                emitter.uv(i, sprite.getU(quad.u(i)), sprite.getV(quad.v(i)));
                emitter.color(i, 0xFF000000 | quad.colour());
            }
            emitter.nominalFace(quad.face());
            emitter.cullFace(null);
            emitter.material(material);
            emitter.emit();
        }
    }
}
