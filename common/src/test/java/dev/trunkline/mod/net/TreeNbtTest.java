package dev.trunkline.mod.net;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.trunkline.core.persist.Tree;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.List;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import org.junit.jupiter.api.Test;

class TreeNbtTest {
    private static CompoundTag disk(CompoundTag tag) throws IOException {
        var bytes = new ByteArrayOutputStream();
        NbtIo.write(tag, new DataOutputStream(bytes));
        return NbtIo.read(new DataInputStream(new ByteArrayInputStream(bytes.toByteArray())), NbtAccounter.unlimitedHeap());
    }

    /** NBT writes a string of more than 65535 encoded bytes as an empty one. */
    @Test
    void longTextSurvivesTheDisk() throws IOException {
        var ascii = "x".repeat(70_000);
        var wide = "é".repeat(40_000);
        var tree = new Tree().put("a", ascii).put("b", wide).put("short", "s")
                .put("list", List.of("first", ascii, "last"));
        var read = TreeNbt.read(disk(TreeNbt.write(tree)));
        assertEquals(ascii, read.getString("a"));
        assertEquals(wide, read.getString("b"));
        assertEquals("s", read.getString("short"));
        assertEquals(TreeNbt.write(tree), TreeNbt.write(read));
    }

    @Test
    void theCompoundOfAnUnchangedBlockIsMadeOnce() {
        var block = new Tree().put("pos", "a").put("attributes", List.of("owner", "me"));
        var tree = new Tree().put("now", 1L).put("nodes", List.of(block));
        var kept = new java.util.WeakHashMap<Tree, CompoundTag>();
        var first = TreeNbt.write(tree, "nodes", kept);
        var second = TreeNbt.write(new Tree().put("now", 2L).put("nodes", List.of(block)), "nodes", kept);
        assertEquals(TreeNbt.write(tree), first);
        org.junit.jupiter.api.Assertions.assertSame(first.getList("nodes", 10).get(0), second.getList("nodes", 10).get(0));
    }
}
