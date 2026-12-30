package dev.trunkline.testing;

import dan200.computercraft.api.filesystem.Mount;
import java.io.IOException;
import java.nio.channels.SeekableByteChannel;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

/** Layers one mount over another, as a data pack's ROM files are layered over CC's in game. */
final class OverlayMount implements Mount {
    private final Mount top;
    private final Mount base;

    OverlayMount(Mount top, Mount base) {
        this.top = top;
        this.base = base;
    }

    private Mount pick(String path) throws IOException {
        return top.exists(path) ? top : base;
    }

    @Override
    public boolean exists(String path) throws IOException {
        return top.exists(path) || base.exists(path);
    }

    @Override
    public boolean isDirectory(String path) throws IOException {
        return pick(path).isDirectory(path);
    }

    @Override
    public long getSize(String path) throws IOException {
        return pick(path).getSize(path);
    }

    @Override
    public SeekableByteChannel openForRead(String path) throws IOException {
        return pick(path).openForRead(path);
    }

    @Override
    public void list(String path, List<String> contents) throws IOException {
        var all = new LinkedHashSet<String>();
        for (var mount : new Mount[] { base, top }) {
            if (mount.exists(path) && mount.isDirectory(path)) {
                var part = new ArrayList<String>();
                mount.list(path, part);
                all.addAll(part);
            }
        }
        contents.addAll(all);
    }
}
