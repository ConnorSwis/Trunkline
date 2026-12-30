package dev.trunkline.neoforge.client;

import dev.trunkline.client.LightModels;
import dev.trunkline.client.model.CableMesh;
import dev.trunkline.mod.TrunklineMod;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.core.Direction;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.client.ChunkRenderTypeSet;
import net.neoforged.neoforge.client.event.ModelEvent;
import net.neoforged.neoforge.client.model.BakedModelWrapper;
import net.neoforged.neoforge.client.model.QuadTransformers;
import net.neoforged.neoforge.client.model.data.ModelData;
import org.jetbrains.annotations.Nullable;

/**
 * Makes the lit lamps ({@link LightModels}) full bright. The lamps are parts inside a block's multipart model,
 * which the baking event does not hand out one by one, so the whole block model is wrapped and the lamps are
 * picked out of its quads: they get the full light map and no ambient occlusion, and go to the cutout layer, as
 * on Fabric.
 */
final class NeoForgeLampModels {
    private NeoForgeLampModels() {
    }

    static void register(IEventBus modBus) {
        modBus.addListener(NeoForgeLampModels::modify);
    }

    private static void modify(ModelEvent.ModifyBakingResult event) {
        event.getModels().replaceAll((id, model) -> {
            // Cables have no lamps, and their models are wrapped by NeoForgeCableModels.
            if (!id.id().getNamespace().equals(TrunklineMod.ID) || id.getVariant().equals("inventory")
                    || CableMesh.isCableModel(id.id(), id.getVariant())) {
                return model;
            }
            return new Model(model);
        });
    }

    private record Key(BlockState state, @Nullable Direction side, @Nullable RenderType type) {
    }

    private record Split(List<BakedQuad> plain, List<BakedQuad> lamps) {
    }

    private static final class Model extends BakedModelWrapper<BakedModel> {
        /** By state, side and layer only: the block models here have no random variants and no model data. */
        private final Map<Key, Split> splits = new ConcurrentHashMap<>();
        private final Map<BlockState, Boolean> lamps = new ConcurrentHashMap<>();

        Model(BakedModel wrapped) {
            super(wrapped);
        }

        /** The quads of one side, of one layer, or of every layer for no render type. */
        private Split split(BlockState state, @Nullable Direction side, ModelData data, @Nullable RenderType type) {
            return splits.computeIfAbsent(new Key(state, side, type), key -> {
                var plain = new ArrayList<BakedQuad>();
                var lamps = new ArrayList<BakedQuad>();
                for (var quad : originalModel.getQuads(state, side, RandomSource.create(42), data, type)) {
                    if (LightModels.litQuad(quad.isShade(), quad.getSprite().contents().name())) lamps.add(bright(quad));
                    else plain.add(quad);
                }
                return new Split(List.copyOf(plain), List.copyOf(lamps));
            });
        }

        private static BakedQuad bright(BakedQuad quad) {
            var vertices = quad.getVertices().clone();
            var lit = new BakedQuad(vertices, quad.getTintIndex(), quad.getDirection(), quad.getSprite(), false,
                    false);
            QuadTransformers.applyingLightmap(LightTexture.FULL_BRIGHT).processInPlace(lit);
            return lit;
        }

        @Override
        public List<BakedQuad> getQuads(@Nullable BlockState state, @Nullable Direction side, RandomSource random,
                ModelData data, @Nullable RenderType type) {
            if (state == null) return originalModel.getQuads(state, side, random, data, type);
            // What the model itself has in this layer. A simple model gives its quads for any layer asked.
            boolean has = type == null || originalModel.getRenderTypes(state, random, data).contains(type);
            var plain = has ? split(state, side, data, type).plain() : List.<BakedQuad>of();
            if (type != null && type != RenderType.cutout()) return plain;
            // The lamps, whichever layer the model lists them in, are drawn in the cutout layer.
            var lamps = split(state, side, data, null).lamps();
            if (lamps.isEmpty()) return plain;
            if (plain.isEmpty()) return lamps;
            var all = new ArrayList<BakedQuad>(plain);
            all.addAll(lamps);
            return all;
        }

        @Override
        public ChunkRenderTypeSet getRenderTypes(BlockState state, RandomSource random, ModelData data) {
            var types = originalModel.getRenderTypes(state, random, data);
            // Lamps on the block's outer faces are culled with those faces, so every side has to be asked.
            boolean lit = lamps.computeIfAbsent(state, key -> {
                if (!split(key, null, data, null).lamps().isEmpty()) return true;
                for (var side : Direction.values()) {
                    if (!split(key, side, data, null).lamps().isEmpty()) return true;
                }
                return false;
            });
            return lit ? ChunkRenderTypeSet.union(types, ChunkRenderTypeSet.of(RenderType.cutout())) : types;
        }
    }
}
