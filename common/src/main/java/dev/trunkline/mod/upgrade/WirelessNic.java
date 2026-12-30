package dev.trunkline.mod.upgrade;

import dev.trunkline.core.addr.DeviceId;
import dev.trunkline.mod.net.NetworkService;
import java.util.Optional;
import net.minecraft.core.component.DataComponentPatch;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.CustomData;

/** What the pocket and turtle forms of the wireless card share: the device id, kept on the item. */
final class WirelessNic {
    private static final String DEVICE = "trunklineDevice";

    private WirelessNic() {
    }

    /** The id stored in an upgrade's data, or a new one. Null if this world's network is off. */
    static DeviceId read(DataComponentPatch data) {
        var stored = stored(data);
        if (stored != null) return stored;
        var service = NetworkService.current();
        return service == null || service.engine() == null ? null : service.engine().newDeviceId();
    }

    static DeviceId stored(DataComponentPatch data) {
        Optional<? extends CustomData> custom = data.get(DataComponents.CUSTOM_DATA);
        if (custom == null || custom.isEmpty()) return null;
        var tag = custom.get().copyTag();
        return tag.contains(DEVICE) ? new DeviceId(tag.getLong(DEVICE)) : null;
    }

    static DataComponentPatch write(DeviceId device) {
        var tag = new CompoundTag();
        tag.putLong(DEVICE, device.value());
        return DataComponentPatch.builder().set(DataComponents.CUSTOM_DATA, CustomData.of(tag)).build();
    }

    /** Only the id travels between the item and the computer. */
    static DataComponentPatch fromItem(ItemStack stack) {
        var id = stored(stack.getComponentsPatch());
        return id == null ? DataComponentPatch.EMPTY : write(id);
    }
}
