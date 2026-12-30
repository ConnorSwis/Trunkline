package dev.trunkline.mod;

import java.util.Collections;
import java.util.Map;
import java.util.TreeMap;
import net.minecraft.nbt.CompoundTag;

/**
 * Which computers may use a device with private contents (fax machine):
 * computer id to a set of bits, at most {@link #MAX} computers. Only the owner of the device or an operator sets
 * them, on the device's screen; no Lua method does. Saved with the device's block entity. Server thread only.
 */
public final class DeviceGrants {
    public static final int MAX = 8;
    // Fax machine.
    public static final int SEND = 1;
    public static final int RECEIVE = 2;
    public static final int READ = 4;
    public static final int ADMIN = 8;

    private static final int ALL = SEND | RECEIVE | READ | ADMIN;

    private final TreeMap<Integer, Integer> grants = new TreeMap<>();

    /** Whether the computer has every bit of {@code bits}. */
    public boolean has(int computer, int bits) {
        return bits != 0 && (mask(computer) & bits) == bits;
    }

    public int mask(int computer) {
        return grants.getOrDefault(computer, 0);
    }

    /** A mask of 0 removes the computer. False if there is no room for another. */
    public boolean set(int computer, int mask) {
        if (computer < 0) return false;
        int bits = mask & ALL;
        if (bits == 0) {
            grants.remove(computer);
            return true;
        }
        if (!grants.containsKey(computer) && grants.size() >= MAX) return false;
        grants.put(computer, bits);
        return true;
    }

    /** By computer id, in the order of the ids. */
    public Map<Integer, Integer> all() {
        return Collections.unmodifiableMap(new TreeMap<>(grants));
    }

    public void clear() {
        grants.clear();
    }

    public CompoundTag save() {
        var tag = new CompoundTag();
        tag.putIntArray("ids", grants.keySet().stream().mapToInt(Integer::intValue).toArray());
        tag.putIntArray("masks", grants.values().stream().mapToInt(Integer::intValue).toArray());
        return tag;
    }

    public void load(CompoundTag tag) {
        grants.clear();
        var ids = tag.getIntArray("ids");
        var masks = tag.getIntArray("masks");
        for (int i = 0; i < Math.min(ids.length, masks.length); i++) set(ids[i], masks[i]);
    }
}
