package dev.trunkline.client.ui;

import dev.trunkline.mod.block.Lights;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;

/** What the block a screen is about looks like now, read from the world the client sees. */
public final class LightState {
    private LightState() {
    }

    /** The status light of the block at {@code pos}, or null if it has none or is not there. */
    public static Lights of(BlockPos pos) {
        var level = Minecraft.getInstance().level;
        if (level == null || pos == null) return null;
        var state = level.getBlockState(pos);
        return state.hasProperty(Lights.PROPERTY) ? state.getValue(Lights.PROPERTY) : null;
    }

    public static int colour(Lights light) {
        return switch (light) {
            case OFF -> Theme.LIGHT_OFF;
            case SETUP -> Theme.LIGHT_SETUP;
            case IDLE -> Theme.LIGHT_IDLE;
            case BUSY -> Theme.LIGHT_BUSY;
            case FAULT -> Theme.LIGHT_FAULT;
        };
    }

    /** "Off", "Setup", "Ready", "Busy" or "Fault". */
    public static Component name(Lights light) {
        return Theme.t("light." + light.getSerializedName());
    }

    public static Pill pill(Lights light) {
        return new Pill(name(light), null, colour(light));
    }

    /** The colour the owner dyed the device at {@code pos}, or {@code standard}. */
    public static int accent(BlockPos pos, int standard) {
        var level = Minecraft.getInstance().level;
        if (level != null && pos != null
                && level.getBlockEntity(pos) instanceof dev.trunkline.mod.block.DeviceBlockEntity device
                && device.accent() >= 0) {
            return 0xFF000000 | device.accent();
        }
        return standard;
    }

    /** The item of the block at {@code pos}; empty if there is none. */
    public static ItemStack item(BlockPos pos) {
        var level = Minecraft.getInstance().level;
        if (level == null || pos == null) return ItemStack.EMPTY;
        return new ItemStack(level.getBlockState(pos).getBlock());
    }
}
