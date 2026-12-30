package dev.trunkline.mod.cell;

import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.persist.Migrations;
import dev.trunkline.core.persist.PersistException;
import dev.trunkline.core.persist.Tree;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;

/**
 * The data of every cellphone of a world, keyed by the id the item carries. To change the format append one
 * step to {@link #MIGRATIONS}; data of an earlier or newer version is refused so that it is kept as it is. On disk the
 * phones are split into {@link #SHARDS} files by their id (see {@link CellSavedData}).
 */
public final class PhoneDirectory {
    /** Steps from one save format to the next; none yet. */
    static final Migrations MIGRATIONS = new Migrations(List.of());
    public static final int MAX_PHONES = 2000;
    /** Files the phones of a world are spread over. */
    public static final int SHARDS = 64;

    private final Map<UUID, PhoneData> phones = new LinkedHashMap<>();
    /** Whether the disk has room for another phone. */
    private BooleanSupplier room = () -> true;
    /** Shards whose file cannot be used: their phones must not be replaced by empty ones. */
    private long unusable;

    /** The file a phone is kept in: the low six bits of its id. */
    public static int shard(UUID id) {
        return (int) (id.getLeastSignificantBits() & (SHARDS - 1));
    }

    void room(BooleanSupplier check) {
        room = check;
    }

    void unusable(int shard) {
        unusable |= 1L << shard;
    }

    boolean usable(int shard) {
        return (unusable & 1L << shard) == 0;
    }

    public PhoneData get(UUID id) {
        return phones.get(id);
    }

    /** The data of a phone, created empty on first use; an unused empty one makes room if there are too many. */
    public PhoneData getOrCreate(UUID id) {
        var data = phones.get(id);
        if (data != null) return data;
        if (!usable(shard(id))) throw new NetException("data_unreadable", "this phone's data cannot be used");
        if (!room.getAsBoolean()) throw new NetException("storage_full", "the server's disk is nearly full");
        if (phones.size() >= MAX_PHONES) {
            var spare = phones.values().stream().filter(PhoneData::empty).findFirst()
                    .orElseThrow(() -> new NetException("limit", "this world has too many phones"));
            phones.remove(spare.id);
        }
        data = new PhoneData(id);
        phones.put(id, data);
        return data;
    }

    public int size() {
        return phones.size();
    }

    public Tree save() {
        return MIGRATIONS.header()
                .put("phones", phones.values().stream().map(PhoneData::save).toList());
    }

    /** The phones of one shard, in the same form as {@link #save()}. */
    public Tree save(int shard) {
        return MIGRATIONS.header().put("phones", phones.values().stream()
                .filter(phone -> shard(phone.id) == shard).map(PhoneData::save).toList());
    }

    /** As {@link #save(int)}, sharing nothing which may still be changed, so that another thread may read it. */
    Tree snapshot(int shard) {
        return detached(save(shard));
    }

    private static Tree detached(Tree tree) {
        var out = new Tree();
        tree.asMap().forEach((key, value) -> out.put(key, switch (value) {
            case byte[] bytes -> bytes.clone();
            case Tree inner -> detached(inner);
            case List<?> list -> list.stream()
                    .map(e -> e instanceof Tree inner ? detached(inner) : e).toList();
            default -> value;
        }));
        return out;
    }

    /** Adds the phones of stored data, or none of them if one is here already. */
    void add(Tree stored) {
        var loaded = load(stored);
        for (var id : loaded.phones.keySet()) {
            if (phones.containsKey(id)) throw new PersistException("a phone is stored twice");
        }
        phones.putAll(loaded.phones);
    }

    /** Whether stored data was written by a newer version than this one. */
    static boolean newer(Tree stored) {
        return stored.getLong("version") > MIGRATIONS.currentVersion();
    }

    public static PhoneDirectory load(Tree stored) {
        var root = MIGRATIONS.upgrade(stored);
        var out = new PhoneDirectory();
        for (var tree : root.getTrees("phones")) {
            var data = PhoneData.load(tree);
            if (out.phones.put(data.id, data) != null) throw new PersistException("a phone is stored twice");
        }
        return out;
    }
}
