package dev.trunkline.mod.net;

import static dev.trunkline.gametest.GameTests.EMPTY_STRUCTURE;

import dev.trunkline.core.addr.DeviceId;
import dev.trunkline.core.router.Suggestions;
import dev.trunkline.mod.TrunklineConfig;
import dev.trunkline.mod.persist.WorldStore;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;

/** How the world's network data is written and what happens when it is damaged. */
public final class StorageGameTests {
    private static CompoundTag read(Path file) {
        try {
            return NbtIo.readCompressed(file, NbtAccounter.unlimitedHeap()).getCompound("data");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void savingKeepsThePreviousFile(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        try {
            var dir = Files.createTempDirectory("trunkline-save");
            var file = dir.resolve("trunkline.dat");
            var data = new NetworkData((CompoundTag) null);
            var service = new NetworkService(server, new TrunklineConfig(), data); // attaches itself, which makes it dirty
            data.save(file.toFile(), server.registryAccess());
            WorldStore.get(server).flush();
            var first = read(file);
            helper.assertTrue(!data.isDirty(), "a written network is still dirty");
            var backup = dir.resolve("trunkline.dat.bak");
            data.setDirty();
            data.save(file.toFile(), server.registryAccess());
            WorldStore.get(server).flush();
            helper.assertTrue(!Files.exists(backup), "an unchanged network was written again");
            service.engine().suggestions().set(new DeviceId(1), new Suggestions.Suggestion("start.isp.craft", "", ""));
            data.setDirty();
            data.save(file.toFile(), server.registryAccess());
            WorldStore.get(server).flush();
            helper.assertTrue(Files.exists(backup), "no copy of the previous file is kept");
            helper.assertTrue(read(backup).equals(first), "the copy is not the previous file");
            try (var files = Files.list(dir)) {
                helper.assertTrue(files.count() == 2, "temporary files are left behind");
            }
            try (var files = Files.walk(dir)) {
                files.sorted(java.util.Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        helper.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void aDamagedRackListTurnsNetworkingOffInsteadOfStoppingTheServer(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        var original = new NetworkData((CompoundTag) null);
        new NetworkService(server, new TrunklineConfig(), original);
        var good = original.save(new CompoundTag(), server.registryAccess());
        for (var broken : new String[] { "{}", "{pos:\"nonsense\",owner:[I;0,0,0,0]}" }) {
            var stored = good.copy();
            var list = new ListTag();
            try {
                list.add(net.minecraft.nbt.TagParser.parseTag(broken));
            } catch (com.mojang.brigadier.exceptions.CommandSyntaxException e) {
                throw new IllegalStateException(e);
            }
            var racks = new CompoundTag();
            racks.put("racks", list);
            stored.put(NetworkData.RACKS, racks);
            var service = new NetworkService(server, new TrunklineConfig(), new NetworkData(stored));
            helper.assertTrue(service.engine() == null, "loaded with the rack entry " + broken);
        }
        helper.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void theFiguresAreForOperatorsOnly(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        var dispatcher = server.getCommands().getDispatcher();
        var operator = server.createCommandSourceStack().withPermission(2).withSuppressedOutput();
        try {
            helper.assertTrue(dispatcher.execute("trunkline stats", operator) == 1, "no figures");
            helper.assertTrue(dispatcher.execute("trunkline stats --json", operator) == 1, "no JSON figures");
        } catch (com.mojang.brigadier.exceptions.CommandSyntaxException e) {
            throw new IllegalStateException(e);
        }
        try {
            dispatcher.execute("trunkline stats", operator.withPermission(0));
            helper.fail("anyone may read the figures");
        } catch (com.mojang.brigadier.exceptions.CommandSyntaxException expected) {
            // Refused, as it should be.
        }
        helper.succeed();
    }
}
