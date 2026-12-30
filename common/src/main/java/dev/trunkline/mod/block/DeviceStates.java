package dev.trunkline.mod.block;

import java.util.List;
import java.util.Locale;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.StringRepresentable;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.HorizontalDirectionalBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BooleanProperty;
import net.minecraft.world.level.block.state.properties.EnumProperty;
import net.minecraft.world.level.block.state.properties.IntegerProperty;
import net.minecraft.world.level.block.state.properties.Property;

/**
 * The block state properties by which the devices show their own facts, their defaults, and the one way they are
 * changed: sent to clients only, without saving the chunk for it.
 */
public final class DeviceStates {
    public enum Tier implements StringRepresentable {
        BASIC, ADVANCED, ENTERPRISE, CARRIER;

        /** The tier of a device's {@code tier} attribute; old devices without one show as basic. */
        public static Tier of(String text) {
            for (var tier : values()) {
                if (tier.getSerializedName().equals(text)) return tier;
            }
            return BASIC;
        }

        @Override
        public String getSerializedName() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    /** How many wireless devices are connected. */
    public enum Clients implements StringRepresentable {
        NONE, FEW, MANY;

        public static Clients of(int count) {
            return count == 0 ? NONE : count <= 3 ? FEW : MANY;
        }

        @Override
        public String getSerializedName() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    public enum Link implements StringRepresentable {
        ALONE, PAIRED, UP;

        @Override
        public String getSerializedName() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    public enum Call implements StringRepresentable {
        IDLE, RINGING, ACTIVE;

        @Override
        public String getSerializedName() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    public enum Pattern implements StringRepresentable {
        OFF, STEADY, BLINK, PULSE, ALARM;

        /** The pattern of the given name, or null. */
        public static Pattern named(String name) {
            for (var pattern : values()) {
                if (pattern.getSerializedName().equals(name)) return pattern;
            }
            return null;
        }

        /** How a lamp copies a device's lights. */
        public static Pattern of(Lights lights) {
            return switch (lights) {
                case OFF -> OFF;
                case SETUP -> BLINK;
                case IDLE -> STEADY;
                case BUSY -> PULSE;
                case FAULT -> ALARM;
            };
        }

        @Override
        public String getSerializedName() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    public static final EnumProperty<Tier> TIER = EnumProperty.create("tier", Tier.class);
    public static final IntegerProperty LINKS = IntegerProperty.create("links", 0, 4);
    public static final BooleanProperty SECURED = BooleanProperty.create("secured");
    public static final EnumProperty<Clients> CLIENTS = EnumProperty.create("clients", Clients.class);
    public static final BooleanProperty COMPUTER = BooleanProperty.create("computer");
    public static final IntegerProperty LOAD = IntegerProperty.create("load", 0, 4);
    public static final EnumProperty<Link> LINK = EnumProperty.create("link", Link.class);
    public static final BooleanProperty TOP = BooleanProperty.create("top");
    public static final EnumProperty<Call> CALL = EnumProperty.create("call", Call.class);
    public static final BooleanProperty NOTICE = BooleanProperty.create("notice");
    public static final BooleanProperty PAPER = BooleanProperty.create("paper");
    public static final BooleanProperty TRAY = BooleanProperty.create("tray");
    /** The doors of a locker, in slot order. */
    public static final List<BooleanProperty> SLOTS = List.of(BooleanProperty.create("s1"),
            BooleanProperty.create("s2"), BooleanProperty.create("s3"), BooleanProperty.create("s4"),
            BooleanProperty.create("s5"), BooleanProperty.create("s6"));
    public static final EnumProperty<Pattern> PATTERN = EnumProperty.create("pattern", Pattern.class);
    public static final BooleanProperty POWERED = BooleanProperty.create("powered");

    private DeviceStates() {
    }

    /** {@code state} with every property of this class (and facing and lights) which it has at its default. */
    public static BlockState defaults(BlockState state) {
        state = set(state, Lights.PROPERTY, Lights.OFF);
        state = set(state, HorizontalDirectionalBlock.FACING, Direction.NORTH);
        state = set(state, TIER, Tier.BASIC);
        state = set(state, LINKS, 0);
        state = set(state, SECURED, false);
        state = set(state, CLIENTS, Clients.NONE);
        state = set(state, COMPUTER, false);
        state = set(state, LOAD, 0);
        state = set(state, LINK, Link.ALONE);
        state = set(state, TOP, true);
        state = set(state, CALL, Call.IDLE);
        state = set(state, NOTICE, false);
        state = set(state, PAPER, false);
        state = set(state, TRAY, false);
        for (var slot : SLOTS) state = set(state, slot, false);
        state = set(state, PATTERN, Pattern.OFF);
        return set(state, POWERED, false);
    }

    /** {@code state} with the value, if it has the property at all. */
    public static <T extends Comparable<T>> BlockState set(BlockState state, Property<T> property, T value) {
        return state.hasProperty(property) ? state.setValue(property, value) : state;
    }

    /** What a comparator reads from a device which only has its lights: off 0, setup 4, working 8, fault 15. */
    public static int comparator(Lights lights) {
        return switch (lights) {
            case OFF -> 0;
            case SETUP -> 4;
            case IDLE, BUSY -> 8;
            case FAULT -> 15;
        };
    }

    /**
     * Shows {@code next} in place of {@code old}: clients are told, shapes and neighbours are left alone, and the
     * chunk is not saved for it. Comparators and redstone beside the block hear of it only when what they read
     * changed, and lamps fixed to it follow its lights. Does nothing if the two are the same. Server thread only.
     */
    public static void show(ServerLevel level, BlockPos pos, BlockState old, BlockState next) {
        if (old == next) return;
        var chunk = level.getChunkAt(pos);
        boolean unsaved = chunk.isUnsaved();
        int before = old.hasAnalogOutputSignal() ? old.getAnalogOutputSignal(level, pos) : 0;
        level.setBlock(pos, next, Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE);
        if (!unsaved) chunk.setUnsaved(false);
        if (next.hasAnalogOutputSignal() && next.getAnalogOutputSignal(level, pos) != before) {
            level.updateNeighbourForOutputSignal(pos, next.getBlock());
        }
        if (next.isSignalSource() && power(level, pos, old) != power(level, pos, next)) {
            level.updateNeighborsAt(pos, next.getBlock());
        }
    }

    /** The weak power of a state on all sides together: changes of it must reach the neighbours. */
    private static int power(ServerLevel level, BlockPos pos, BlockState state) {
        int power = 0;
        for (var side : Direction.values()) power = power * 16 + state.getSignal(level, pos, side);
        return power;
    }
}
