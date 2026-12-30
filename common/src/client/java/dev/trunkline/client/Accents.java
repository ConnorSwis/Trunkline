package dev.trunkline.client;

import dev.trunkline.mod.ModContent;
import dev.trunkline.mod.block.CableColour;
import dev.trunkline.mod.block.DeviceBlockEntity;
import dev.trunkline.mod.block.DeviceStates;
import dev.trunkline.mod.lamp.SignalLampBlockEntity;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.BlockAndTintGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;

/**
 * The colours of the tinted parts of the models: tint 1 is a device's accent (its own, or the one of its kind),
 * tint 2 the light of a signal lamp. The loaders only register these handlers.
 */
public final class Accents {
    private static final int UNTINTED = -1;
    private static final int ACCENT = 1;
    private static final int LAMP = 2;
    private static final int JACKET = 3;

    private Accents() {
    }

    /** The blocks which have tinted parts, each with the colour it has by itself. */
    private static int standard(Block block) {
        if (block == ModContent.ROUTER) return 0x35B8C9;
        if (block == ModContent.NETWORK_SWITCH) return 0x3F78D8;
        if (block == ModContent.ACCESS_POINT) return 0x7FA6D8;
        if (block == ModContent.NETWORK_INTERFACE) return 0x9AA3AD;
        if (block == ModContent.SERVER_RACK) return 0x5B6B7C;
        if (block == ModContent.REGISTRY_NODE) return 0x9A5BC8;
        if (block == ModContent.BACKBONE_TERMINAL) return 0x1FA59A;
        if (block == ModContent.RADIO_TOWER || block == ModContent.TOWER_MAST) return 0xC8452F;
        if (block == ModContent.PHONE) return 0xB8433A;
        if (block == ModContent.FAX_MACHINE) return 0xB79B62;
        if (block == ModContent.LOCKER) return 0x6D8FB3;
        if (block == ModContent.CABLE_TAP) return 0xE0B83A;
        if (block == ModContent.NETWORK_RELAY) return 0xD04848;
        return 0xFFFFFF;
    }

    public static List<Block> blocks() {
        return List.of(ModContent.ROUTER, ModContent.NETWORK_SWITCH, ModContent.ACCESS_POINT,
                ModContent.NETWORK_INTERFACE, ModContent.SERVER_RACK, ModContent.REGISTRY_NODE,
                ModContent.BACKBONE_TERMINAL, ModContent.RADIO_TOWER, ModContent.TOWER_MAST,
                ModContent.PHONE, ModContent.FAX_MACHINE, ModContent.LOCKER,
                ModContent.SIGNAL_LAMP, ModContent.CABLE_TAP, ModContent.NETWORK_RELAY, ModContent.COPPER_CABLE,
                ModContent.FIBER_CABLE, ModContent.PATCH_CABLE);
    }

    public static List<ItemStack> items() {
        var out = new ArrayList<ItemStack>();
        for (var block : blocks()) out.add(new ItemStack(block));
        out.add(new ItemStack(ModContent.HANDSET));
        return out;
    }

    /** The light of a lamp which copies the device behind it: the colours of the status lights. */
    private static int copied(DeviceStates.Pattern pattern) {
        return switch (pattern) {
            case OFF -> 0x3A3F45;
            case STEADY -> 0x3DDC84;
            case BLINK -> 0x3B82F6;
            case PULSE -> 0xFFB020;
            case ALARM -> 0xFF3B30;
        };
    }

    /** RGB, or -1 to leave the face as it is. */
    public static int block(BlockState state, BlockAndTintGetter level, BlockPos pos, int tint) {
        var entity = level == null || pos == null ? null : level.getBlockEntity(pos);
        if (tint == ACCENT) {
            int own = entity instanceof DeviceBlockEntity device ? device.accent() : -1;
            return own >= 0 ? own : standard(state.getBlock());
        }
        if (tint == LAMP && state.hasProperty(DeviceStates.PATTERN)) {
            int own = entity instanceof SignalLampBlockEntity lamp ? lamp.rgb() : -1;
            var pattern = state.getValue(DeviceStates.PATTERN);
            return own >= 0 ? own : copied(pattern);
        }
        if (tint == JACKET) return CableColour.of(state).rgb();
        return UNTINTED;
    }

    /** ARGB, as item colours are. */
    public static int item(ItemStack stack, int tint) {
        // The receiver is a part of the desk phone, and has its colour.
        var block = stack.is(ModContent.HANDSET) ? ModContent.PHONE : Block.byItem(stack.getItem());
        if (tint == ACCENT) return 0xFF000000 | standard(block);
        if (tint == LAMP) return 0xFF000000 | copied(DeviceStates.Pattern.STEADY);
        return UNTINTED;
    }
}
