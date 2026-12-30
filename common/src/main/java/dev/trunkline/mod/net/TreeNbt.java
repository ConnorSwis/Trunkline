package dev.trunkline.mod.net;

import dev.trunkline.core.persist.PersistException;
import dev.trunkline.core.persist.Tree;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.minecraft.nbt.ByteArrayTag;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.LongTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;

/**
 * Maps the core's neutral tree to NBT and back. An NBT string holds at most 65535 bytes of modified UTF-8, and
 * Minecraft writes a longer one as empty; such a text is stored as the bytes of a one-entry compound instead.
 */
public final class TreeNbt {
    /** The only key of such a compound; no tree of the core uses it. */
    private static final String LONG_TEXT = "#text";
    private static final int MAX_STRING_BYTES = 65535;

    private TreeNbt() {
    }

    private static boolean fits(String text) {
        if (text.length() <= MAX_STRING_BYTES / 3) return true;
        long bytes = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            bytes += c >= 1 && c <= 0x7F ? 1 : c <= 0x7FF ? 2 : 3;
        }
        return bytes <= MAX_STRING_BYTES;
    }

    private static CompoundTag longText(String text) {
        var out = new CompoundTag();
        out.put(LONG_TEXT, new ByteArrayTag(text.getBytes(StandardCharsets.UTF_8)));
        return out;
    }

    public static CompoundTag write(Tree tree) {
        var out = new CompoundTag();
        tree.asMap().forEach((key, value) -> out.put(key, tag(value)));
        return out;
    }

    /**
     * As {@link #write(Tree)}, but the compounds of the trees in the list {@code cached} are made once for each
     * tree and given again: such a tree and the compound made of it must not be changed.
     */
    static CompoundTag write(Tree tree, String cached, Map<Tree, CompoundTag> kept) {
        var out = new CompoundTag();
        tree.asMap().forEach((key, value) -> {
            if (key.equals(cached)) {
                var list = new ListTag();
                for (var each : tree.getTrees(key)) list.add(kept.computeIfAbsent(each, TreeNbt::write));
                out.put(key, list);
            } else {
                out.put(key, tag(value));
            }
        });
        return out;
    }

    private static Tag tag(Object value) {
        return switch (value) {
            case Long number -> LongTag.valueOf(number);
            case String text -> fits(text) ? StringTag.valueOf(text) : longText(text);
            case byte[] bytes -> new ByteArrayTag(bytes.clone());
            case Tree tree -> write(tree);
            case List<?> list -> {
                var out = new ListTag();
                // A list holds one kind of tag, so one long text makes all of its texts compounds.
                boolean wrap = list.stream().anyMatch(e -> e instanceof String text && !fits(text));
                for (var element : list) out.add(wrap && element instanceof String text ? longText(text) : tag(element));
                yield out;
            }
            default -> throw new PersistException("unsupported value " + value.getClass().getName());
        };
    }

    public static Tree read(CompoundTag tag) {
        var out = new Tree();
        for (var key : tag.getAllKeys()) out.put(key, value(tag.get(key)));
        return out;
    }

    private static Object value(Tag tag) {
        return switch (tag) {
            case LongTag number -> number.getAsLong();
            case StringTag text -> text.getAsString();
            case ByteArrayTag bytes -> bytes.getAsByteArray().clone();
            case CompoundTag compound -> compound.size() == 1 && compound.get(LONG_TEXT) instanceof ByteArrayTag text
                    ? new String(text.getAsByteArray(), StandardCharsets.UTF_8) : read(compound);
            case ListTag list -> {
                var out = new ArrayList<Object>(list.size());
                for (var element : list) out.add(value(element));
                yield out;
            }
            default -> throw new PersistException("unexpected tag type " + tag.getId());
        };
    }
}
