package dev.trunkline.platform;

import net.minecraft.core.Registry;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;

/** Where shared code lists every registered object; the loader adds each when its registry is open. */
public interface ContentSink {
    <T> void add(ResourceKey<? extends Registry<T>> registry, ResourceLocation id, T value);
}
