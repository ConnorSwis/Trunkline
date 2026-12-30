package dev.trunkline.mod.gui.screen;

import java.util.List;
import net.minecraft.core.BlockPos;

/** A network interface block. {@code computer} is -1 while no computer uses it. */
public record NicView(BlockPos pos, boolean manage, int revision, Health health, String name, int computer,
        String label, boolean running, String interfaceName, boolean manual, String address, String router,
        List<String> dns, boolean cable, boolean rackFull, boolean passwordSet, String deviceId)
        implements ScreenView {
}
