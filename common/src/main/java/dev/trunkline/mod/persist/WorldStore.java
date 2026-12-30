package dev.trunkline.mod.persist;

import dev.trunkline.core.engine.Stats;
import dev.trunkline.mod.TrunklineMod;
import dev.trunkline.mod.net.AtomicFiles;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.Tag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.LevelResource;

/**
 * The files under {@code <world>/data/trunkline/}: one writer thread for each server, latest snapshot wins for
 * each file, order kept, joined when the server stops. Nobody else calls {@code AtomicFiles}.
 *
 * <p>A file holds {@code {format, data, DataVersion}}, gzipped; the one before it stays as {@code .bak}. All
 * methods are for the server thread.
 *
 * <p>Owner: storage (internet contract section 6).
 */
public final class WorldStore {
    /** A stored file which exists but cannot be used. The feature stays off; nothing is overwritten. */
    public static final class Unreadable extends RuntimeException {
        private final boolean newer;

        public Unreadable(String message) {
            this(message, false);
        }

        /** {@code newer}: written by a newer version of the mod, so not even the backup is to be used. */
        public Unreadable(String message, boolean newer) {
            super(message);
            this.newer = newer;
        }

        public boolean newer() {
            return newer;
        }
    }

    /** The layout of the wrapper around each file's data. */
    static final int FORMAT = 1;
    /** Ticks between a change and the writing of it, at most. */
    public static final int FLUSH_TICKS = 100;
    /** Ticks before a write which failed is tried again. */
    static final int RETRY_TICKS = 600;
    private static final int GUARD_TICKS = 600;
    private static final long WARN_MILLIS = 300_000;
    private static final Pattern NAME = Pattern.compile("[a-z0-9_-]{1,64}(/[a-z0-9_-]{1,64}){0,3}");

    private static WorldStore current;

    private final MinecraftServer server;
    private final Path root;
    private final SaveQueue queue = new SaveQueue();
    private final SpaceGuard guard;
    private final Map<String, Stored> handles = new LinkedHashMap<>();
    private final Set<Stored> dirty = new LinkedHashSet<>();
    private final ConcurrentLinkedQueue<Stored> failed = new ConcurrentLinkedQueue<>();
    /** What {@link Handle#writeBehind} has to tell, for the server thread. */
    private final ConcurrentLinkedQueue<Runnable> answers = new ConcurrentLinkedQueue<>();
    private final Map<String, Object> attached = new LinkedHashMap<>();
    /** Sizes of the files this store has read or written, for the figures. */
    private final Map<Path, Long> sizes = new java.util.concurrent.ConcurrentHashMap<>();
    private int reserveMB = 256;
    private long ticks;
    private long warnedSpace = -WARN_MILLIS;
    private long failures;
    private long refused;

    private WorldStore(MinecraftServer server, Path root) {
        this.server = server;
        this.root = root;
        this.guard = new SpaceGuard(root, queue, System::currentTimeMillis);
    }

    /** A store of its own for a folder, for tests and tools; the caller closes it with {@link #close}. */
    public static WorldStore open(Path directory) {
        return new WorldStore(null, directory);
    }

    /** Called by {@code Lifecycle} when the overworld loads, before anything registers. */
    public static void start(MinecraftServer server) {
        if (current != null) current.close();
        // The figures of an earlier world of the same game are not this one's.
        Stats.shared().reset();
        current = new WorldStore(server,
                server.getWorldPath(LevelResource.ROOT).resolve("data").resolve(TrunklineMod.ID));
        Stats.shared().register("store", current::gauges);
    }

    /** The store of this server; started if it was not (tests). Server thread. */
    public static WorldStore get(MinecraftServer server) {
        if (current == null || current.server != server) start(server);
        return current;
    }

    /** Once a tick: does nothing unless a flush is due. */
    public static void serverTick(MinecraftServer server) {
        if (current != null && current.server == server) current.tick();
    }

    /** Flushes, joins the writer and forgets the server. */
    public static void stop(MinecraftServer server) {
        if (current != null && current.server == server) {
            current.close();
            Stats.shared().unregister("store");
            Stats.shared().unregister("phones");
            current = null;
        }
    }

    /** What the server thread does when a vanilla {@code save-all flush} asks for everything to be on disk. */
    public static void flushAll(MinecraftServer server) {
        if (current != null && current.server == server) current.flush();
    }

    /** {@code storage.reserveMB} (0 off) and {@code storage.asyncSaves}. */
    public void configure(int reserveMB, boolean async) {
        this.reserveMB = reserveMB;
        queue.async(async);
    }

    /** The folder of this store. */
    public Path directory() {
        return root;
    }

    /** One object for each name and server, made on first use; forgotten with the store. */
    @SuppressWarnings("unchecked")
    public <T> T attachment(String name, Supplier<T> make) {
        var found = attached.get(name);
        if (found == null) {
            found = make.get();
            attached.put(name, found);
        }
        return (T) found;
    }

    private Path file(String name, String suffix) {
        if (!NAME.matcher(name).matches()) throw new IllegalArgumentException("not a stored name: " + name);
        return root.resolve(name + suffix);
    }

    /**
     * The handle of {@code data/trunkline/<name>.dat}; {@code name} is a relative path such as {@code phones/0a},
     * {@code fax/<32 hex>}, {@code webapps} or {@code world}. {@code snapshot} is asked on the
     * server thread. Registering a name again replaces its snapshot.
     */
    public Handle register(String name, Supplier<CompoundTag> snapshot) {
        var found = handles.get(name);
        if (found == null) {
            found = new Stored(name, file(name, ".dat"));
            handles.put(name, found);
        }
        found.snapshot = snapshot;
        return found;
    }

    /** The names under a folder such as {@code fax}, without {@code .dat}. */
    public List<String> list(String folder) {
        queue.drain();
        var names = new TreeSet<String>();
        var directory = root.resolve(folder);
        if (Files.isDirectory(directory)) {
            try (var files = Files.list(directory)) {
                files.forEach(path -> {
                    var file = path.getFileName().toString();
                    // A file of which only the backup is left still exists.
                    if (file.endsWith(".bak")) file = file.substring(0, file.length() - 4);
                    if (!file.endsWith(".dat")) return;
                    var name = file.substring(0, file.length() - 4);
                    if (NAME.matcher(folder + "/" + name).matches()) names.add(name);
                });
            } catch (IOException e) {
                throw new Unreadable("cannot list " + directory + ": " + e.getMessage());
            }
        }
        for (var stored : dirty) {
            if (stored.name.startsWith(folder + "/")) names.add(stored.name.substring(folder.length() + 1));
        }
        return new ArrayList<>(names);
    }

    /** Whether there is room for a write of this kind; the caller refuses with {@code storage_full}. */
    public boolean admits(StorageClass cls) {
        if (cls == StorageClass.OWNED_UPDATE || reserveMB <= 0) return true;
        long usable = guard.usable();
        if (usable >= reserveMB * 1024L * 1024) return true;
        refused++;
        Stats.shared().count("store.refused", 1);
        long now = System.currentTimeMillis();
        if (now - warnedSpace >= WARN_MILLIS) {
            warnedSpace = now;
            TrunklineMod.LOG.warn("Trunkline: less than {} MB of disk is free ({} MB). New documents, phones and "
                    + "the like are refused; what exists is still saved.", reserveMB, usable / (1024 * 1024));
        }
        return false;
    }

    /**
     * Writes a file outside this folder through the same thread and in the same order, for world data which
     * keeps its old place ({@code data/trunkline.dat}). {@code wrapped} must not be changed afterwards.
     */
    public void write(Path file, CompoundTag wrapped, boolean keepPrevious, Consumer<Boolean> done) {
        queue.submit(file, () -> writeFile(file, wrapped, keepPrevious), ok -> {
            if (!ok) count("store.write_fail");
            if (done != null) done.accept(ok);
        });
    }

    /** {@link #write}, waiting for it: true means it is on disk. For what must be there before it is answered. */
    public boolean writeNow(Path file, CompoundTag wrapped, boolean keepPrevious) {
        boolean ok = queue.runNow(file, () -> writeFile(file, wrapped, keepPrevious));
        if (!ok) count("store.write_fail");
        return ok;
    }

    private void writeFile(Path file, CompoundTag wrapped, boolean keepPrevious) throws IOException {
        long start = System.nanoTime();
        AtomicFiles.write(wrapped, file, keepPrevious);
        long size = Files.size(file);
        sizes.put(file, size);
        Stats.shared().time("store.write", System.nanoTime() - start);
        Stats.shared().count("store.writes", 1);
        Stats.shared().count("store.bytes", size);
    }

    private void count(String counter) {
        Stats.shared().count(counter, 1);
        synchronized (this) {
            failures++;
        }
    }

    private void answer() {
        for (var next = answers.poll(); next != null; next = answers.poll()) next.run();
    }

    private void tick() {
        ticks++;
        answer();
        for (var stored = failed.poll(); stored != null; stored = failed.poll()) {
            stored.retryAt = ticks + RETRY_TICKS;
            dirty.add(stored);
        }
        if (ticks % FLUSH_TICKS == 0 && !dirty.isEmpty()) writeDirty(false);
        if (ticks % GUARD_TICKS == 0 && reserveMB > 0) guard.usable();
    }

    private void writeDirty(boolean all) {
        for (var stored : List.copyOf(dirty)) {
            if (!all && stored.retryAt > ticks) continue;
            dirty.remove(stored);
            var wrapped = stored.wrapped();
            if (wrapped == null) continue;
            queue.submit(stored.file, () -> stored.write(wrapped), ok -> {
                if (!ok) {
                    count("store.write_fail");
                    failed.add(stored);
                }
            });
        }
    }

    /** Writes everything dirty and waits for it. */
    public void flush() {
        for (var stored = failed.poll(); stored != null; stored = failed.poll()) dirty.add(stored);
        writeDirty(true);
        queue.drain();
        answer();
    }

    /** {@link #flush}, then ends the writer. What could not be written is reported. */
    public void close() {
        flush();
        queue.close();
        for (var stored = failed.poll(); stored != null; stored = failed.poll()) dirty.add(stored);
        if (!dirty.isEmpty()) {
            TrunklineMod.LOG.error("Trunkline could NOT save {}; the previous files are still there",
                    dirty.stream().map(stored -> stored.name).toList());
        }
    }

    private List<Stats.Gauge> gauges() {
        long bytes = sizes.values().stream().mapToLong(Long::longValue).sum();
        var out = new ArrayList<Stats.Gauge>();
        out.add(new Stats.Gauge("store.pending", queue.size() + dirty.size(), handles.size() + 1, "files"));
        out.add(new Stats.Gauge("store.files", sizes.size(), 0, "files"));
        out.add(new Stats.Gauge("store.file_bytes", bytes, 0, "bytes"));
        synchronized (this) {
            out.add(new Stats.Gauge("store.failures", failures, 0, "count"));
        }
        out.add(new Stats.Gauge("store.refused", refused, 0, "count"));
        out.add(new Stats.Gauge("store.disk_free", guard.usable(), reserveMB * 1024L * 1024, "bytes"));
        return out;
    }

    /** Replaces where the free space figure comes from; for tests. */
    void spaceSource(java.util.function.LongSupplier source) {
        guard.source(source);
    }

    // ---- reading ----

    private record Read(CompoundTag data, int format) {
    }

    /** Null if the file is missing or not a whole stored file. */
    private static Read read(Path file) {
        if (!Files.isRegularFile(file)) return null;
        try {
            var tag = NbtIo.readCompressed(file, NbtAccounter.unlimitedHeap());
            int format = tag.getInt("format");
            if (format > FORMAT) return new Read(null, format);
            return tag.contains("data", Tag.TAG_COMPOUND) ? new Read(tag.getCompound("data"), format) : null;
        } catch (IOException | RuntimeException e) {
            TrunklineMod.LOG.error("Trunkline cannot read {}", file, e);
            return null;
        }
    }

    /** True if the check accepts it; a refusal of a newer version is passed on. */
    private static boolean usable(Read read, Consumer<CompoundTag> check, Path file) {
        if (read == null) return false;
        if (read.data() == null) throw new Unreadable(file + " was written by a newer version", true);
        try {
            check.accept(read.data());
            return true;
        } catch (Unreadable e) {
            throw e;
        } catch (RuntimeException e) {
            TrunklineMod.LOG.error("Trunkline cannot use what {} holds", file, e);
            return false;
        }
    }

    // ---- one file ----

    private final class Stored implements Handle {
        private final String name;
        private final Path file;
        private Supplier<CompoundTag> snapshot;
        private FileJournal journal;
        /** The file could not be used: it is left alone until the server stops. */
        private boolean blocked;
        /** The file on disk is known to be good, so it may become the backup. */
        private volatile boolean trusted;
        private long retryAt;
        /** Set once somebody asks for {@link #writeChanged}: the digest of the data the file holds is kept. */
        private volatile boolean compared;
        /** Null while it is not known what the file holds. */
        private volatile byte[] onDisk;

        Stored(String name, Path file) {
            this.name = name;
            this.file = file;
        }

        @Override
        public void markDirty() {
            if (!blocked) dirty.add(this);
        }

        /** A new snapshot in its wrapper, or null if there is none to be had. */
        private CompoundTag wrapped() {
            try {
                var data = snapshot.get();
                return data == null ? null : wrap(data.copy());
            } catch (RuntimeException e) {
                TrunklineMod.LOG.error("Trunkline could not take the content of {}", name, e);
                retryAt = ticks + RETRY_TICKS;
                dirty.add(this);
                return null;
            }
        }

        private CompoundTag wrap(CompoundTag data) {
            var out = new CompoundTag();
            out.putInt("format", FORMAT);
            out.put("data", data);
            return NbtUtils.addCurrentDataVersion(out);
        }

        @Override
        public void holds(CompoundTag data) {
            compared = true;
            onDisk = digest(data);
        }

        @Override
        public void writeChanged(Supplier<CompoundTag> data) {
            if (blocked) return;
            compared = true;
            queue.submit(file, () -> {
                // Against what is on disk, not what was last asked for: that may have been replaced unwritten.
                var made = data.get();
                var held = onDisk;
                if (held == null || !MessageDigest.isEqual(held, digest(made))) write(wrap(made));
            }, ok -> {
                if (!ok) {
                    count("store.write_fail");
                    failed.add(this);
                }
            });
        }

        /** On the writer thread. A file nobody has read is looked at before it may replace the backup. */
        private void write(CompoundTag wrapped) throws IOException {
            boolean good = true;
            if (!trusted && Files.exists(file)) {
                var found = read(file);
                if (found != null && found.data() == null) {
                    throw new IOException(file + " was written by a newer version and is left untouched");
                }
                good = found != null;
            }
            onDisk = null;
            writeFile(file, wrapped, good);
            trusted = true;
            if (compared) onDisk = digest(wrapped.getCompound("data"));
        }

        @Override
        public boolean writeNow() {
            if (blocked) return false;
            dirty.remove(this);
            var wrapped = wrapped();
            if (wrapped == null) return false;
            boolean ok = queue.runNow(file, () -> write(wrapped));
            if (!ok) {
                count("store.write_fail");
                retryAt = ticks + RETRY_TICKS;
                dirty.add(this);
            }
            return ok;
        }

        @Override
        public void writeBehind(Consumer<Boolean> done) {
            var wrapped = blocked ? null : wrapped();
            if (wrapped == null) {
                answers.add(() -> done.accept(false));
                return;
            }
            dirty.remove(this);
            queue.submit(file, () -> write(wrapped), ok -> {
                if (!ok) {
                    count("store.write_fail");
                    failed.add(this);
                }
                answers.add(() -> done.accept(ok));
            });
        }

        @Override
        public CompoundTag load() {
            return load(tag -> {
            });
        }

        @Override
        public CompoundTag load(Consumer<CompoundTag> check) {
            queue.await(file);
            var backup = AtomicFiles.backup(file);
            boolean there = Files.exists(file);
            if (!there && !Files.exists(backup)) {
                blocked = false;
                return null;
            }
            try {
                var main = read(file);
                if (usable(main, check, file)) {
                    trusted = true;
                    blocked = false;
                    sizes.put(file, size(file));
                    return main.data();
                }
                var previous = read(backup);
                if (!usable(previous, check, backup)) {
                    throw new Unreadable(file + " cannot be used and there is no usable backup; both are left alone");
                }
                if (there) {
                    TrunklineMod.LOG.warn("Trunkline: the unreadable file is kept as {}", AtomicFiles.keepAside(file));
                }
                TrunklineMod.LOG.warn("Trunkline: {} is missing or cannot be used; using the previous copy, {}. "
                        + "Changes made after that copy are lost.", file, backup);
                trusted = false;
                restore(backup);
                blocked = false;
                return previous.data();
            } catch (Unreadable e) {
                blocked = true;
                dirty.remove(this);
                throw e;
            } catch (IOException e) {
                blocked = true;
                dirty.remove(this);
                throw new Unreadable(file + " cannot be copied aside: " + e.getMessage());
            }
        }

        /** Puts the backup in the place of the damaged file, leaving the backup where it is. */
        private void restore(Path backup) {
            var next = file.resolveSibling(file.getFileName() + ".tmp");
            try {
                Files.copy(backup, next, StandardCopyOption.REPLACE_EXISTING);
                AtomicFiles.force(next);
                Files.move(next, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                trusted = true;
            } catch (IOException e) {
                // Not trusted: the next write will not copy the damaged file over the backup.
                TrunklineMod.LOG.error("Trunkline could not restore {}", file, e);
            }
        }

        @Override
        public boolean delete() {
            if (blocked) return false;
            dirty.remove(this);
            boolean ok = queue.runNow(file, () -> {
                // The backup first: a crash in between must not bring the deleted content back from it.
                Files.deleteIfExists(AtomicFiles.backup(file));
                Files.deleteIfExists(file);
                sizes.remove(file);
                AtomicFiles.forceDirectory(file);
                onDisk = null;
            });
            trusted = false;
            return ok;
        }

        @Override
        public Journal journal() {
            if (journal == null) {
                journal = new FileJournal(file(name, ".journal"), () -> {
                    if (blocked || dirty.contains(this)) return false;
                    queue.await(file);
                    // A write which failed a moment ago is not yet back in the dirty set.
                    return !failed.contains(this);
                }, () -> !blocked);
            }
            return journal;
        }
    }

    private static byte[] digest(CompoundTag tag) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            try (var out = new DataOutputStream(new DigestOutputStream(OutputStream.nullOutputStream(), digest))) {
                NbtIo.write(tag, out);
            }
            return digest.digest();
        } catch (NoSuchAlgorithmException | IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static long size(Path file) {
        try {
            return Files.size(file);
        } catch (IOException e) {
            return 0;
        }
    }
}
