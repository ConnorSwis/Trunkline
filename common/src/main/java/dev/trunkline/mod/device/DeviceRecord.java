package dev.trunkline.mod.device;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.item.ItemStack;

/**
 * What the vault keeps of one device: a named section of settings for each part of it, and the things that were in
 * a part's slots. Never changed after it is made.
 */
public record DeviceRecord(Map<String, CompoundTag> sections, Map<String, List<ItemStack>> items) {
    public static final DeviceRecord EMPTY = new DeviceRecord(Map.of(), Map.of());

    public DeviceRecord {
        sections = Collections.unmodifiableMap(new LinkedHashMap<>(sections));
        items = Collections.unmodifiableMap(new LinkedHashMap<>(items));
    }

    /** The settings of a part, or null. */
    public CompoundTag section(String name) {
        return sections.get(name);
    }

    /** The slots of a part as they were; empty if it kept none. */
    public List<ItemStack> items(String name) {
        return items.getOrDefault(name, List.of());
    }

    /** The faxes a fax machine has kept, received and sent; they are not things in slots. */
    public int storedFaxes() {
        var fax = sections.get("fax");
        if (fax == null) return 0;
        var book = fax.getCompound("book");
        return book.getList("received", Tag.TAG_COMPOUND).size() + book.getList("sent", Tag.TAG_COMPOUND).size();
    }

    /** The upgraded hardware tier of a router, switch or backbone terminal, or "" for a basic or older one. */
    public String tier() {
        for (var name : List.of("router", "switch", "backbone")) {
            var part = sections.get(name);
            if (part == null) continue;
            var attributes = part.getList("attributes", Tag.TAG_STRING);
            for (int i = 0; i + 1 < attributes.size(); i += 2) {
                if (attributes.getString(i).equals("tier")) {
                    var tier = attributes.getString(i + 1);
                    return tier.equals("basic") || tier.length() > 16 ? "" : tier;
                }
            }
        }
        return "";
    }

    public boolean hasItems() {
        return items.values().stream().anyMatch(list -> list.stream().anyMatch(stack -> !stack.isEmpty()));
    }

    /**
     * Whether putting this back takes something out of the vault which must not exist twice: things in slots, or
     * a fax machine's book.
     */
    public boolean mustBeWritten() {
        var fax = sections.get("fax");
        return hasItems() || fax != null && fax.contains("book");
    }

    public DeviceRecord withoutItems() {
        return new DeviceRecord(sections, Map.of());
    }

    /** The settings only: without things in slots and without a fax machine's book. */
    public DeviceRecord withoutStored() {
        var fax = sections.get("fax");
        if (fax == null || !fax.contains("book")) return withoutItems();
        var parts = new LinkedHashMap<>(sections);
        var rest = fax.copy();
        rest.remove("book");
        parts.put("fax", rest);
        return new DeviceRecord(parts, Map.of());
    }

    public CompoundTag save(HolderLookup.Provider registries) {
        var parts = new CompoundTag();
        sections.forEach(parts::put);
        var slots = new CompoundTag();
        items.forEach((name, list) -> {
            var out = new ListTag();
            for (int slot = 0; slot < list.size(); slot++) {
                if (list.get(slot).isEmpty()) continue;
                var entry = new CompoundTag();
                entry.putInt("slot", slot);
                entry.put("item", list.get(slot).save(registries));
                out.add(entry);
            }
            var part = new CompoundTag();
            part.putInt("size", list.size());
            part.put("slots", out);
            slots.put(name, part);
        });
        var tag = new CompoundTag();
        tag.put("parts", parts);
        tag.put("items", slots);
        return tag;
    }

    public static DeviceRecord load(CompoundTag tag, HolderLookup.Provider registries) {
        var sections = new LinkedHashMap<String, CompoundTag>();
        var parts = tag.getCompound("parts");
        for (var name : parts.getAllKeys()) sections.put(name, parts.getCompound(name));
        var items = new LinkedHashMap<String, List<ItemStack>>();
        var slots = tag.getCompound("items");
        for (var name : slots.getAllKeys()) {
            var part = slots.getCompound(name);
            var list = new ArrayList<>(Collections.nCopies(Math.clamp(part.getInt("size"), 0, 256), ItemStack.EMPTY));
            for (var element : part.getList("slots", Tag.TAG_COMPOUND)) {
                var entry = (CompoundTag) element;
                int slot = entry.getInt("slot");
                if (slot >= 0 && slot < list.size()) {
                    list.set(slot, ItemStack.parseOptional(registries, entry.getCompound("item")));
                }
            }
            items.put(name, list);
        }
        return new DeviceRecord(sections, items);
    }
}
