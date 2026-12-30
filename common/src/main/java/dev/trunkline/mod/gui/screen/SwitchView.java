package dev.trunkline.mod.gui.screen;

import java.util.List;
import net.minecraft.core.BlockPos;

public record SwitchView(BlockPos pos, boolean manage, int revision, Health health, String name, List<Link> links,
        List<DeviceRow> devices, long packets, long bytes, long drops, String deviceId, boolean passwordSet,
        String tier, boolean approval, List<WaitingDevice> waiting, int approved) implements ScreenView {
    /** A view with nothing about device approval. */
    public SwitchView(BlockPos pos, boolean manage, int revision, Health health, String name, List<Link> links,
            List<DeviceRow> devices, long packets, long bytes, long drops, String deviceId, boolean passwordSet,
            String tier) {
        this(pos, manage, revision, health, name, links, devices, packets, bytes, drops, deviceId, passwordSet, tier,
                false, List.of(), 0);
    }

    /** A view which does not say the tier. */
    public SwitchView(BlockPos pos, boolean manage, int revision, Health health, String name, List<Link> links,
            List<DeviceRow> devices, long packets, long bytes, long drops, String deviceId, boolean passwordSet) {
        this(pos, manage, revision, health, name, links, devices, packets, bytes, drops, deviceId, passwordSet, "");
    }

    /** One of the six sides. */
    public record Link(int side, Attached attached) {
    }
}
