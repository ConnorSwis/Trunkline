package dev.trunkline.mod.locker;

import dev.trunkline.core.graph.NodePos;
import dev.trunkline.core.locker.Keypad;
import dev.trunkline.core.locker.LockerBook;
import dev.trunkline.core.locker.LockerCommands;
import dev.trunkline.core.locker.LockerException;
import dev.trunkline.core.security.Crypto;
import dev.trunkline.mod.TrunklineMod;
import dev.trunkline.mod.persist.Handle;
import dev.trunkline.mod.persist.WorldStore;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.MinecraftServer;

/**
 * The codes, keys and network settings of every locker, by position, in {@code data/trunkline/lockers.dat}, so
 * that a locker in an unloaded chunk answers its owner. The things themselves are saved with the chunk; a list of
 * what is in each slot is kept here too, which is what a remote caller sees. Server thread only.
 */
public final class LockerData {
    private static final String FILE = "lockers";
    private static final int MAX_PASSWORD = 128;
    private static final int ITERATIONS = 10_000;

    public static final class Entry implements LockerCommands.Target {
        private final LockerData data;
        public final LockerBook book = new LockerBook();
        /** Not saved: a restart ends a lock. */
        public final Keypad keypad = new Keypad();
        UUID owner;
        /** Empty until the owner first looks at the network page. */
        String key = "";
        /** Off until the owner says otherwise: a locker stands where anybody can set a computer against it. */
        boolean attached;
        /** The slots somebody has open now. Not saved. */
        final Set<Integer> open = new HashSet<>();
        /** The wireless interface's id, or 0 while the locker has joined no network. */
        long wifiDevice;
        String ssid = "";
        String wifiKey = "";
        String wifiKind = "";
        String wifiOwner = "";
        private final List<List<Map<String, Object>>> items = new ArrayList<>();

        private Entry(LockerData data) {
            this.data = data;
            for (int i = 0; i < LockerBook.SLOTS; i++) items.add(List.of());
        }

        /** The owner page's own password, salted and hashed; null for none. */
        private byte[] passwordSalt;
        private byte[] passwordHash;

        public UUID owner() {
            return owner;
        }

        /** Whether no network key has been made yet; says nothing about the key itself. */
        public boolean hasNoKey() {
            return key.isEmpty();
        }

        /** Stands for the password set now, or null: another one, or none, gives another answer. */
        public Object passwordStamp() {
            return passwordHash;
        }

        public boolean checkPassword(byte[] password) {
            return passwordHash != null && password.length <= MAX_PASSWORD
                    && Crypto.equals(passwordHash, Crypto.passwordHash(password, passwordSalt, ITERATIONS));
        }

        byte[] passwordSalt() {
            return passwordSalt;
        }

        byte[] passwordHash() {
            return passwordHash;
        }

        /** Sets, or with null removes, the password of the owner page. */
        public void setPassword(byte[] password) {
            if (password == null) {
                passwordSalt = null;
                passwordHash = null;
            } else {
                if (password.length < 1 || password.length > MAX_PASSWORD) {
                    throw new LockerException("invalid", "password length");
                }
                passwordSalt = Crypto.randomBytes(16);
                passwordHash = Crypto.passwordHash(password, passwordSalt, ITERATIONS);
            }
            changed();
        }

        @Override
        public LockerBook book() {
            return book;
        }

        @Override
        public List<Map<String, Object>> items(int slot) {
            return items.get(slot);
        }

        void setItems(int slot, List<Map<String, Object>> things) {
            items.set(slot, List.copyOf(things));
        }

        @Override
        public boolean busy(int slot) {
            return open.contains(slot);
        }

        @Override
        public void changed() {
            data.markDirty();
        }
    }

    private final Map<NodePos, Entry> entries = new LinkedHashMap<>();
    private final Handle handle;
    private boolean unreadable;
    /** Stored entries which this version cannot use: written back as they are. */
    private final List<CompoundTag> kept = new ArrayList<>();

    private LockerData(WorldStore store) {
        handle = store.register(FILE, this::save);
        try {
            var tag = handle.load();
            if (tag != null) load(tag);
        } catch (RuntimeException e) {
            // Never written over: the codes can be mended by hand.
            TrunklineMod.LOG.error("Trunkline cannot use data/trunkline/{}.dat; lockers give their slots new codes",
                    FILE, e);
            unreadable = true;
        }
    }

    public static LockerData get(MinecraftServer server) {
        var store = WorldStore.get(server);
        return store.attachment(FILE, () -> new LockerData(store));
    }

    public Entry find(NodePos pos) {
        return entries.get(pos);
    }

    Entry entry(NodePos pos) {
        return entries.computeIfAbsent(pos, p -> new Entry(this));
    }

    void remove(NodePos pos) {
        if (entries.remove(pos) != null) markDirty();
    }

    public Map<NodePos, Entry> all() {
        return java.util.Collections.unmodifiableMap(entries);
    }

    void markDirty() {
        if (!unreadable) handle.markDirty();
    }

    private CompoundTag save() {
        var list = new ListTag();
        entries.forEach((pos, entry) -> {
            var tag = saveSettings(entry);
            tag.putString("pos", pos.toString());
            if (entry.owner != null) tag.putUUID("owner", entry.owner);
            var slots = new ListTag();
            for (var things : entry.items) {
                var stacks = new ListTag();
                for (var thing : things) {
                    var stack = new CompoundTag();
                    stack.putString("name", (String) thing.get("name"));
                    stack.putInt("count", ((Number) thing.get("count")).intValue());
                    stacks.add(stack);
                }
                var slot = new CompoundTag();
                slot.put("things", stacks);
                slots.add(slot);
            }
            tag.put("items", slots);
            list.add(tag);
        });
        kept.forEach(tag -> list.add(tag.copy()));
        var out = new CompoundTag();
        out.put("lockers", list);
        return out;
    }

    private void load(CompoundTag file) {
        for (var element : file.getList("lockers", Tag.TAG_COMPOUND)) {
            var tag = (CompoundTag) element;
            try {
                entries.put(NodePos.parse(tag.getString("pos")), read(tag));
            } catch (RuntimeException e) {
                kept.add(tag.copy());
                TrunklineMod.LOG.error("Trunkline cannot use one locker in data/trunkline/{}.dat; it is left as it is",
                        FILE, e);
            }
        }
    }

    private Entry read(CompoundTag tag) {
        var entry = new Entry(this);
        loadSettings(entry, tag);
        if (tag.hasUUID("owner")) entry.owner = tag.getUUID("owner");
        var slots = tag.getList("items", Tag.TAG_COMPOUND);
        for (int i = 0; i < Math.min(slots.size(), LockerBook.SLOTS); i++) {
            var things = new ArrayList<Map<String, Object>>();
            for (var each : slots.getCompound(i).getList("things", Tag.TAG_COMPOUND)) {
                var stack = (CompoundTag) each;
                things.add(Map.of("name", stack.getString("name"), "count", stack.getInt("count")));
            }
            entry.setItems(i, things);
        }
        return entry;
    }

    /** Codes, key and network: what stays with a locker which is moved. */
    static CompoundTag saveSettings(Entry entry) {
        var tag = new CompoundTag();
        var slots = new ListTag();
        for (int i = 0; i < LockerBook.SLOTS; i++) {
            if (!entry.book.used(i)) continue;
            var slot = new CompoundTag();
            slot.putInt("n", i);
            slot.putString("code", entry.book.code(i));
            slot.putBoolean("keep", entry.book.keep(i));
            slots.add(slot);
        }
        tag.put("slots", slots);
        if (!entry.key.isEmpty()) tag.putString("key", entry.key);
        if (entry.attached) tag.putBoolean("attached", true);
        if (entry.passwordHash != null) {
            tag.putByteArray("passwordSalt", entry.passwordSalt);
            tag.putByteArray("passwordHash", entry.passwordHash);
        }
        if (entry.wifiDevice != 0) {
            tag.putLong("wifi", entry.wifiDevice);
            tag.putString("ssid", entry.ssid);
            tag.putString("wifiKey", entry.wifiKey);
            tag.putString("wifiKind", entry.wifiKind);
            tag.putString("wifiOwner", entry.wifiOwner);
        }
        return tag;
    }

    static void loadSettings(Entry entry, CompoundTag tag) {
        entry.book.reset();
        for (var element : tag.getList("slots", Tag.TAG_COMPOUND)) {
            var slot = (CompoundTag) element;
            entry.book.restore(slot.getInt("n"), slot.getString("code"), slot.getBoolean("keep"));
        }
        entry.key = tag.getString("key");
        entry.attached = tag.getBoolean("attached");
        boolean password = tag.contains("passwordHash");
        entry.passwordSalt = password ? tag.getByteArray("passwordSalt") : null;
        entry.passwordHash = password ? tag.getByteArray("passwordHash") : null;
        entry.wifiDevice = tag.getLong("wifi");
        entry.ssid = tag.getString("ssid");
        entry.wifiKey = tag.getString("wifiKey");
        entry.wifiKind = tag.getString("wifiKind");
        entry.wifiOwner = tag.getString("wifiOwner");
    }
}
