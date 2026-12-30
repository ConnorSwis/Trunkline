package dev.trunkline.neoforge.client;

import dev.trunkline.client.model.CableMesh;
import dev.trunkline.mod.block.CableShapes;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.client.resources.model.Material;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.RandomSource;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.level.BlockAndTintGetter;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.client.ChunkRenderTypeSet;
import net.neoforged.neoforge.client.event.ModelEvent;
import net.neoforged.neoforge.client.model.BakedModelWrapper;
import net.neoforged.neoforge.client.model.data.ModelData;
import net.neoforged.neoforge.client.model.data.ModelProperty;
import net.neoforged.neoforge.client.model.pipeline.QuadBakingVertexConsumer;
import org.jetbrains.annotations.Nullable;

/**
 * Adds to the cables' models what depends on the neighbours ({@link CableMesh}), as a baked model with model
 * data: NeoForge asks for the data when it rebuilds a chunk, which it does when a neighbour changes.
 */
final class NeoForgeCableModels {
    private NeoForgeCableModels() {
    }

    static void register(IEventBus modBus) {
        modBus.addListener(NeoForgeCableModels::modify);
    }

    /** Runs after every resource reload, so the sprites and what was baked with them are new each time. */
    private static void modify(ModelEvent.ModifyBakingResult event) {
        event.getModels().replaceAll((id, model) -> {
            if (!CableMesh.isCableModel(id.id(), id.getVariant())) return model;
            var sprites = new EnumMap<CableShapes.Skin, TextureAtlasSprite>(CableShapes.Skin.class);
            for (var skin : CableShapes.Skin.values()) {
                sprites.put(skin, event.getTextureGetter().apply(new Material(InventoryMenu.BLOCK_ATLAS,
                        id.id().withPath(CableMesh.texture(skin)))));
            }
            return new Model(model, sprites);
        });
    }

    /** The quads which the neighbours make of one cable. */
    private static final ModelProperty<List<BakedQuad>> LOOK = new ModelProperty<>();

    private static final class Model extends BakedModelWrapper<BakedModel> {
        private final EnumMap<CableShapes.Skin, TextureAtlasSprite> sprites;
        private final Map<CableShapes.Drawing, List<BakedQuad>> baked = new ConcurrentHashMap<>();

        Model(BakedModel wrapped, EnumMap<CableShapes.Skin, TextureAtlasSprite> sprites) {
            super(wrapped);
            this.sprites = sprites;
        }

        @Override
        public ModelData getModelData(BlockAndTintGetter level, BlockPos pos, BlockState state, ModelData data) {
            var drawing = CableMesh.drawing(level, pos, state);
            var added = baked.get(drawing);
            if (added == null) {
                if (baked.size() >= CableMesh.MAX_LOOKS) baked.clear();
                added = baked.computeIfAbsent(drawing, this::bake);
            }
            return originalModel.getModelData(level, pos, state, data).derive().with(LOOK, added).build();
        }

        @Override
        public List<BakedQuad> getQuads(@Nullable BlockState state, @Nullable Direction side, RandomSource random,
                ModelData data, @Nullable RenderType type) {
            var look = data.get(LOOK);
            var quads = originalModel.getQuads(state, side, random, data, type);
            if (look == null || side != null || look.isEmpty()
                    || type != null && type != RenderType.cutout()) {
                return quads;
            }
            var all = new ArrayList<BakedQuad>(quads.size() + look.size());
            all.addAll(quads);
            all.addAll(look);
            return all;
        }

        /** A cable's own model is empty, so the layer of the added quads is named here. */
        @Override
        public ChunkRenderTypeSet getRenderTypes(BlockState state, RandomSource random, ModelData data) {
            var types = originalModel.getRenderTypes(state, random, data);
            var look = data.get(LOOK);
            return look == null || look.isEmpty() ? types
                    : ChunkRenderTypeSet.union(types, ChunkRenderTypeSet.of(RenderType.cutout()));
        }

        private List<BakedQuad> bake(CableShapes.Drawing drawing) {
            var out = new ArrayList<BakedQuad>();
            for (var quad : CableMesh.of(drawing)) {
                var sprite = sprites.get(quad.skin());
                var face = quad.face();
                var consumer = new QuadBakingVertexConsumer();
                consumer.setSprite(sprite);
                consumer.setDirection(face);
                consumer.setShade(true);
                consumer.setHasAmbientOcclusion(false);
                int rgb = quad.colour() & 0xFFFFFF;
                for (int i = 0; i < 4; i++) {
                    consumer.addVertex(quad.x(i), quad.y(i), quad.z(i))
                            .setColor(rgb >> 16 & 255, rgb >> 8 & 255, rgb & 255, 255)
                            .setUv(sprite.getU(quad.u(i)), sprite.getV(quad.v(i)))
                            .setNormal(face.getStepX(), face.getStepY(), face.getStepZ());
                }
                out.add(consumer.bakeQuad());
            }
            return List.copyOf(out);
        }
    }
}
