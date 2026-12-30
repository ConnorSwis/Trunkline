package dev.trunkline.mod.block;

import java.util.Locale;
import net.minecraft.util.StringRepresentable;
import net.minecraft.world.level.block.state.properties.EnumProperty;

/**
 * What the status lights of a device show, the same on every device (docs/ARCHITECTURE.md section 2): off = no
 * link, setup (blue) = works but still needs setting up, idle (green) = linked and well, busy (amber) = traffic in
 * the last second, fault (red) = a problem the person has to fix. Only the server's light check sets it.
 */
public enum Lights implements StringRepresentable {
    OFF, SETUP, IDLE, BUSY, FAULT;

    public static final EnumProperty<Lights> PROPERTY = EnumProperty.create("lights", Lights.class);

    @Override
    public String getSerializedName() {
        return name().toLowerCase(Locale.ROOT);
    }
}
