package dev.trunkline.mod.persist;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.function.LongSupplier;

/**
 * The free space of the disk which holds the world, read at most every 30 seconds; after the first time on the
 * writer thread.
 *
 * <p>Owner: storage.
 */
final class SpaceGuard {
    static final long EVERY_MILLIS = 30_000;

    private final SaveQueue queue;
    private LongSupplier space;
    private final LongSupplier clock;
    private volatile long usable = -1;
    private long asked;

    SpaceGuard(Path directory, SaveQueue queue, LongSupplier clock) {
        this.queue = queue;
        this.clock = clock;
        this.space = () -> read(directory);
    }

    /** Replaces where the figure comes from; for tests. */
    void source(LongSupplier source) {
        space = source;
        usable = -1;
    }

    /** Usable bytes, as last read; {@link Long#MAX_VALUE} if the system does not say. */
    long usable() {
        long now = clock.getAsLong();
        if (usable < 0) {
            asked = now;
            usable = space.getAsLong();
        } else if (now - asked >= EVERY_MILLIS) {
            asked = now;
            queue.submit("free space", () -> usable = space.getAsLong(), null);
        }
        return usable;
    }

    private static long read(Path directory) {
        var path = directory.toAbsolutePath();
        while (path != null && !Files.exists(path)) path = path.getParent();
        if (path == null) return Long.MAX_VALUE;
        try {
            long bytes = Files.getFileStore(path).getUsableSpace();
            // Some network file systems answer with a negative number for "a lot".
            return bytes < 0 ? Long.MAX_VALUE : bytes;
        } catch (IOException e) {
            return Long.MAX_VALUE;
        }
    }
}
