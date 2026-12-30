package dev.trunkline.gametest;

import dan200.computercraft.api.ComputerCraftAPI;
import dan200.computercraft.api.filesystem.WritableMount;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.charset.StandardCharsets;
import java.nio.file.OpenOption;
import java.nio.file.StandardOpenOption;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.entity.BlockEntity;

/** Places real CC: Tweaked computers in a GameTest structure. */
public final class TestComputers {
    private static final long DISK_CAPACITY = 1_000_000;

    private TestComputers() {
    }

    /**
     * Places a computer, writes {@code startup} to its disk under a fresh computer id, and turns it on.
     * The computer boots on a following tick, so wait with {@link LuaPacing}.
     */
    public static void boot(GameTestHelper helper, BlockPos pos, String startup) {
        boot(helper, pos, "computer_normal", startup);
    }

    /** As {@link #boot}, with the given CC: Tweaked computer block. Returns the computer id. */
    public static int boot(GameTestHelper helper, BlockPos pos, String block, String startup) {
        return boot(helper, pos, block, startup, new CompoundTag());
    }

    /** As above, with extra saved data for the block, such as a turtle's upgrades. */
    public static int boot(GameTestHelper helper, BlockPos pos, String block, String startup, CompoundTag tag) {
        var id = create(helper, startup);

        helper.setBlock(pos, BuiltInRegistries.BLOCK.get(ResourceLocation.fromNamespaceAndPath("computercraft", block)));

        // "ComputerId" and "On" are the computer's own save tags (CC's save format, not a public API).
        tag.putInt("ComputerId", id);
        tag.putBoolean("On", true);
        blockEntity(helper, pos).loadWithComponents(tag, helper.getLevel().registryAccess());
        return id;
    }

    /** A new computer id with {@code startup} on its disk. */
    public static int create(GameTestHelper helper, String startup) {
        var server = helper.getLevel().getServer();
        var id = ComputerCraftAPI.createUniqueNumberedSaveDir(server, "computer");
        write(ComputerCraftAPI.createSaveDirMount(server, "computer/" + id, DISK_CAPACITY), "startup.lua", startup);
        return id;
    }

    /** Writes a text file to a computer's disk, as a test tells a running program something. */
    public static void put(GameTestHelper helper, int computerId, String path, String contents) {
        write(ComputerCraftAPI.createSaveDirMount(helper.getLevel().getServer(), "computer/" + computerId,
                DISK_CAPACITY), path, contents);
    }

    /** A text file from a computer's disk, or an empty string if it does not exist. */
    public static String read(GameTestHelper helper, int computerId, String path) {
        var disk = ComputerCraftAPI.createSaveDirMount(helper.getLevel().getServer(), "computer/" + computerId,
                DISK_CAPACITY);
        try {
            if (disk == null || !disk.exists(path)) return "";
            try (var channel = disk.openForRead(path)) {
                return new String(Channels.newInputStream(channel).readAllBytes(), StandardCharsets.UTF_8);
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** The computer's label, or an empty string. A cheap way for a test program to report a result. */
    public static String label(GameTestHelper helper, BlockPos pos) {
        return blockEntity(helper, pos).saveWithoutMetadata(helper.getLevel().registryAccess()).getString("Label");
    }

    private static BlockEntity blockEntity(GameTestHelper helper, BlockPos pos) {
        var entity = helper.getLevel().getBlockEntity(helper.absolutePos(pos));
        helper.assertTrue(entity != null, "No computer block entity at " + pos);
        return entity;
    }

    private static void write(WritableMount disk, String path, String contents) {
        if (disk == null) throw new IllegalStateException("No save directory for the test computer");
        var options = Set.<OpenOption>of(StandardOpenOption.WRITE, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
        try (var channel = disk.openFile(path, options)) {
            var buffer = ByteBuffer.wrap(contents.getBytes(StandardCharsets.UTF_8));
            while (buffer.hasRemaining()) channel.write(buffer);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
