package dev.trunkline.mod.persist;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Counts the files under the folders which hold the mod's and the computers' data. It stops after
 * {@link #MAX_FILES}; names and contents of files are not looked at. Allocated space is estimated from a block of
 * 4 KiB, since Java does not say.
 *
 * <p>Owner: storage.
 */
final class StorageWalk {
    static final int MAX_FILES = 50_000;
    static final int BLOCK = 4096;

    /** {@code partial} means the walk stopped at its limit, so that the figures are too small. */
    record Area(String name, long files, long bytes, long allocated, boolean partial) {
    }

    private StorageWalk() {
    }

    /** The named folders, in order; one which does not exist counts nothing. */
    static List<Area> walk(Map<String, Path> folders, int maxFiles) {
        var out = new ArrayList<Area>();
        int[] left = {maxFiles};
        folders.forEach((name, folder) -> out.add(walk(name, folder, left)));
        return out;
    }

    private static Area walk(String name, Path folder, int[] left) {
        long[] total = new long[3];
        boolean[] partial = new boolean[1];
        if (Files.exists(folder)) {
            try {
                Files.walkFileTree(folder, new SimpleFileVisitor<>() {
                    @Override
                    public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
                        if (left[0] <= 0) {
                            partial[0] = true;
                            return FileVisitResult.TERMINATE;
                        }
                        left[0]--;
                        total[0]++;
                        total[1] += attributes.size();
                        total[2] += (attributes.size() + BLOCK - 1) / BLOCK * BLOCK;
                        return FileVisitResult.CONTINUE;
                    }

                    @Override
                    public FileVisitResult visitFileFailed(Path file, IOException error) {
                        // Gone or unreadable while we looked: the figures are estimates anyway.
                        partial[0] = true;
                        return FileVisitResult.CONTINUE;
                    }
                });
            } catch (IOException e) {
                partial[0] = true;
            }
        }
        return new Area(name, total[0], total[1], total[2], partial[0]);
    }

    /** The folders of a world which the figures cover. */
    static Map<String, Path> folders(Path world) {
        var data = world.resolve("data");
        var out = new LinkedHashMap<String, Path>();
        out.put("trunkline", data.resolve("trunkline"));
        out.put("computercraft", world.resolve("computercraft"));
        out.put("backups", world.resolve("trunkline-backup"));
        return out;
    }
}
