package dev.trunkline.mod.device;

import dev.trunkline.mod.block.Accent;
import dev.trunkline.mod.block.DeviceBlockEntity;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;

/** The accent colour and name of a device which the network does not know, such as a server rack. */
final class AccentPart implements DeviceState {
    private final DeviceBlockEntity entity;

    AccentPart(DeviceBlockEntity entity) {
        this.entity = entity;
    }

    @Override
    public String section() {
        return "accent";
    }

    @Override
    public CompoundTag exportState(HolderLookup.Provider registries) {
        var tag = new CompoundTag();
        if (entity.accent() >= 0) tag.putInt("rgb", entity.accent());
        var name = DeviceNames.of(entity);
        if (!name.isEmpty()) tag.putString("name", name);
        return tag;
    }

    @Override
    public void importState(CompoundTag state, DeviceState.Move move, HolderLookup.Provider registries) {
        entity.setAccent(state.contains("rgb") ? state.getInt("rgb") : Accent.NONE);
        DeviceNames.set(entity, DeviceNames.clean(state.getString("name")));
    }

    @Override
    public boolean isDefault() {
        return entity.accent() < 0 && DeviceNames.of(entity).isEmpty();
    }

    @Override
    public String label() {
        return DeviceNames.of(entity);
    }

    @Override
    public void reset() {
        entity.setAccent(Accent.NONE);
        DeviceNames.set(entity, "");
    }
}
