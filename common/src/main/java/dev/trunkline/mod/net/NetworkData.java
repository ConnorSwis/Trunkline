package dev.trunkline.mod.net;

import dev.trunkline.mod.persist.WorldStore;
import java.io.File;
import java.nio.file.Path;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.world.level.saveddata.SavedData;

/**
 * data/trunkline.dat of the overworld: the network engine and the server racks. If stored data cannot be used
 * (damaged, or written by a newer version) it is kept exactly as it was and the network stays off.
 *
 * <p>A world save takes the snapshot here, on the server thread; {@link WorldStore} writes it on its own thread.
 */
public final class NetworkData extends SavedData {
    public static final String NAME = "trunkline";
    static final String NETWORK = "network";
    static final String RACKS = "racks";

    private final CompoundTag loaded;
    private NetworkService service;
    private WorldStore store;
    private final SnapshotGate gate = new SnapshotGate();
    /** The last write did not succeed: the next world save tries again. */
    private volatile boolean failed;

    /** A grant which was applied is not yet known to be on disk. */
    private boolean owed;

    /** False while the file on disk could not be read: it must not replace the backup. */
    volatile boolean fileReadable = true;

    NetworkData(CompoundTag loaded) {
        this.loaded = loaded;
    }

    @Override
    public void save(File file, HolderLookup.Provider registries) {
        if (!isDirty()) return;
        var content = save(new CompoundTag(), registries);
        setDirty(false);
        boolean worth = gate.worthWriting(content, !service.server().isRunning());
        // A write which did not succeed is tried again whether or not anything changed since.
        if (!worth && !failed) return;
        var wrapped = new CompoundTag();
        wrapped.put("data", content);
        NbtUtils.addCurrentDataVersion(wrapped);
        failed = false;
        store.write(file.toPath(), wrapped, fileReadable, ok -> {
            if (ok) fileReadable = true;
            else failed = true;
        });
    }

    /** A grant was applied: {@link #writeOwed} has to succeed before it is answered. */
    void owe() {
        owed = true;
        setDirty();
    }

    /** Writes the file now if a grant is waiting for it. True means nothing is waiting. Server thread. */
    boolean writeOwed(Path file) {
        if (!owed) return true;
        if (service == null) return false;
        var content = save(new CompoundTag(), service.server().registryAccess());
        var wrapped = new CompoundTag();
        wrapped.put("data", content);
        NbtUtils.addCurrentDataVersion(wrapped);
        if (!store.writeNow(file, wrapped, fileReadable)) {
            failed = true;
            return false;
        }
        // A later snapshot which goes back to what was there before this one differs from the file.
        gate.wrote(content);
        failed = false;
        fileReadable = true;
        owed = false;
        return true;
    }

    static SavedData.Factory<NetworkData> factory() {
        // Fabric API allows a null data fixer type for mod data.
        return new SavedData.Factory<>(() -> new NetworkData(null), (tag, registries) -> new NetworkData(tag.copy()), null);
    }

    /** What was read from disk, or null for a new world. */
    CompoundTag loaded() {
        return loaded;
    }

    void attach(NetworkService service) {
        this.service = service;
        this.store = WorldStore.get(service.server());
        setDirty();
    }

    /**
     * Set by every network tick and block change (leases and clocks move), cleared by a save, which writes only
     * what {@link SnapshotGate} finds changed. Never true while
     * the network is off, so that unusable data is not rewritten.
     */
    @Override
    public boolean isDirty() {
        return service != null && (super.isDirty() || failed);
    }

    @Override
    public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
        if (service != null) return service.write(tag);
        if (loaded != null) tag.merge(loaded);
        return tag;
    }
}
