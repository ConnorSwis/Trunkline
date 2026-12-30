package dev.trunkline.gametest;

import static dev.trunkline.gametest.GameTests.EMPTY_STRUCTURE;

import dev.trunkline.core.fax.FaxDocument;
import dev.trunkline.core.fax.ReceivedFax;
import dev.trunkline.mod.ModContent;
import dev.trunkline.mod.TrunklineMod;
import dev.trunkline.mod.device.DevicePointer;
import dev.trunkline.mod.device.DeviceVault;
import dev.trunkline.mod.fax.FaxAction;
import dev.trunkline.mod.fax.FaxData;
import dev.trunkline.mod.fax.FaxLibrary;
import dev.trunkline.mod.fax.FaxScreens;
import dev.trunkline.mod.locker.LockerBlockEntity;
import java.io.IOException;
import java.nio.file.Files;
import java.util.List;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.TagKey;
import net.minecraft.world.Container;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.AABB;

/** Goods, faxes and codes survive strangers, movers, failed writes and blocks which vanish. */
public final class RobustGameTests {
    private static final BlockPos AT = new BlockPos(2, 2, 2);
    private static final BlockPos OTHER = new BlockPos(5, 2, 2);

    private static Players.Recorder join(GameTestHelper helper, String name, GameType mode) {
        var player = Players.join(helper, name, new BlockPos(3, 2, 5));
        player.setGameMode(mode);
        return player;
    }

    private static LockerBlockEntity locker(GameTestHelper helper, BlockPos pos) {
        return (LockerBlockEntity) helper.getLevel().getBlockEntity(helper.absolutePos(pos));
    }

    /** A locker of {@code owner} with three diamonds under the code 4444. */
    private static LockerBlockEntity stocked(GameTestHelper helper, BlockPos pos, Players.Recorder owner) {
        helper.setBlock(pos.below(), Blocks.STONE);
        Devices.place(helper, pos, ModContent.LOCKER, owner);
        var locker = locker(helper, pos);
        locker.contents().rows.set(0, new ItemStack(Items.DIAMOND, 3));
        locker.setCode(0, "4444");
        locker.stored();
        return locker;
    }

    private static List<ItemEntity> drops(GameTestHelper helper, BlockPos pos) {
        return helper.getLevel().getEntitiesOfClass(ItemEntity.class, new AABB(helper.absolutePos(pos)).inflate(1.5));
    }

    private static int diamonds(GameTestHelper helper, BlockPos pos) {
        return drops(helper, pos).stream().filter(e -> e.getItem().is(Items.DIAMOND))
                .mapToInt(e -> e.getItem().getCount()).sum();
    }

    private static void done(GameTestHelper helper, List<Players.Recorder> players, BlockPos... blocks) {
        for (var pos : blocks) {
            if (helper.getLevel().getBlockEntity(helper.absolutePos(pos)) instanceof LockerBlockEntity locker) {
                locker.contents().clear();
            }
            drops(helper, pos).forEach(ItemEntity::discard);
        }
        Network.clear(helper, blocks);
        players.forEach(Players.Recorder::leave);
        helper.succeed();
    }

    /** As a machine of another mod breaks with a player of its own: no mining speed asked, only the event. */
    @GameTest(template = EMPTY_STRUCTURE)
    public void aStrangersMachineCannotBreakALocker(GameTestHelper helper) {
        var alice = join(helper, "rob-break-a", GameType.SURVIVAL);
        var bob = join(helper, "rob-break-b", GameType.SURVIVAL);
        stocked(helper, AT, alice);
        bob.gameMode.destroyBlock(helper.absolutePos(AT));
        helper.assertTrue(helper.getBlockState(AT).is(ModContent.LOCKER), "a stranger broke the locker");
        alice.gameMode.destroyBlock(helper.absolutePos(AT));
        helper.assertTrue(helper.getBlockState(AT).isAir(), "the owner cannot break it");
        drops(helper, AT).forEach(ItemEntity::discard);
        stocked(helper, AT, alice);
        bob.setGameMode(GameType.CREATIVE);
        bob.gameMode.destroyBlock(helper.absolutePos(AT));
        helper.assertTrue(helper.getBlockState(AT).isAir(), "creative mode may");
        done(helper, List.of(alice, bob), AT);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void monstersAndMoversLeaveDevicesAlone(GameTestHelper helper) {
        var locker = ModContent.LOCKER.defaultBlockState();
        helper.assertTrue(locker.is(BlockTags.WITHER_IMMUNE), "a wither takes lockers");
        helper.assertTrue(locker.is(BlockTags.DRAGON_IMMUNE), "the dragon takes lockers");
        // Create's drills ask for the hardness and this tag, and fire no break event.
        helper.assertTrue(locker.is(TagKey.create(Registries.BLOCK, ResourceLocation.parse("create:non_breakable"))),
                "a drill takes lockers");
        for (var id : List.of("c:relocation_not_supported", "create:non_movable")) {
            var tag = TagKey.create(Registries.BLOCK, ResourceLocation.parse(id));
            for (Block block : List.of(ModContent.LOCKER, ModContent.FAX_MACHINE, ModContent.ROUTER,
                    ModContent.PHONE)) {
                helper.assertTrue(block.defaultBlockState().is(tag), block + " is not in " + id);
            }
        }
        helper.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void destroyingACarriedOffLockerGivesNothing(GameTestHelper helper) {
        var alice = join(helper, "rob-item-a", GameType.SURVIVAL);
        stocked(helper, AT, alice);
        var item = Moves.take(helper, AT);
        var at = helper.absolutePos(AT);
        var entity = new ItemEntity(helper.getLevel(), at.getX() + 0.5, at.getY() + 0.5, at.getZ() + 0.5,
                item.copy());
        helper.getLevel().addFreshEntity(entity);
        entity.hurt(helper.getLevel().damageSources().cactus(), 100);
        helper.assertTrue(diamonds(helper, AT) == 0, "the goods fell out of the destroyed item");
        var vault = DeviceVault.get(helper.getLevel().getServer());
        helper.assertTrue(vault.info(item.get(DevicePointer.TYPE).id()).contents(), "the goods are not kept");
        done(helper, List.of(alice), AT);
    }

    private static void command(GameTestHelper helper, String command, BlockPos from, BlockPos to, String mode) {
        var a = helper.absolutePos(from);
        var b = helper.absolutePos(to);
        var server = helper.getLevel().getServer();
        server.getCommands().performPrefixedCommand(
                server.createCommandSourceStack().withLevel(helper.getLevel()).withSuppressedOutput(),
                "%s %d %d %d %d %d %d %d %d %d %s".formatted(command, a.getX(), a.getY(), a.getZ(), a.getX(),
                        a.getY(), a.getZ(), b.getX(), b.getY(), b.getZ(), mode));
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 100)
    public void cloneMoveKeepsCodesAndKeyAndLeavesNoCopy(GameTestHelper helper) {
        var alice = join(helper, "rob-move-a", GameType.SURVIVAL);
        var service = Network.service(helper);
        var first = stocked(helper, AT, alice);
        var key = service.lockers().key(first);
        var id = first.deviceId();
        helper.setBlock(OTHER.below(), Blocks.STONE);
        command(helper, "clone", AT, OTHER, "replace move");
        helper.runAfterDelay(5, () -> {
            var moved = locker(helper, OTHER);
            helper.assertTrue(id.equals(moved.deviceId()), "another device");
            helper.assertTrue(moved.entry().book.used(0) && moved.entry().book.code(0).equals("4444"), "code lost");
            helper.assertTrue(key.equals(service.lockers().key(moved)), "key lost");
            helper.assertTrue(moved.contents().count(0) == 3, "goods");
            var vault = DeviceVault.get(helper.getLevel().getServer());
            helper.assertTrue(vault.info(id).live() && vault.give(id).isEmpty(), "the goods can be had twice");
            done(helper, List.of(alice), AT, OTHER);
        });
    }

    /** A block which vanished without the block being told, as a world editor or a restored region leaves it. */
    private static void vanish(GameTestHelper helper, BlockPos pos) {
        var at = helper.absolutePos(pos);
        var level = helper.getLevel();
        level.removeBlockEntity(at);
        var chunk = level.getChunkAt(at);
        chunk.getSection(chunk.getSectionIndex(at.getY())).setBlockState(at.getX() & 15, at.getY() & 15,
                at.getZ() & 15, Blocks.AIR.defaultBlockState());
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void thingsTakenAfterASaveDoNotComeBack(GameTestHelper helper) {
        var alice = join(helper, "rob-stale-a", GameType.SURVIVAL);
        stocked(helper, AT, alice);
        var item = Moves.take(helper, AT);
        Moves.put(helper, OTHER, item, alice);
        var server = helper.getLevel().getServer();
        server.saveAllChunks(true, true, false);
        // The customer collects, and later the block is gone without a word.
        locker(helper, OTHER).contents().clear();
        vanish(helper, OTHER);
        var again = DeviceVault.get(server).give(item.get(DevicePointer.TYPE).id());
        helper.assertTrue(!again.isEmpty(), "an operator cannot make the locker again");
        helper.assertTrue(!again.get(DevicePointer.TYPE).contents(), "collected goods are back");
        done(helper, List.of(alice), AT, OTHER);
    }

    /** A save without flush leaves out a chunk it saved in the last seconds; the record has to wait for it. */
    @GameTest(template = EMPTY_STRUCTURE)
    public void goodsAreNotForgottenBeforeTheirChunkIsWritten(GameTestHelper helper) {
        var alice = join(helper, "rob-cool-a", GameType.SURVIVAL);
        stocked(helper, AT, alice);
        var item = Moves.take(helper, AT);
        var id = item.get(DevicePointer.TYPE).id();
        var server = helper.getLevel().getServer();
        helper.setBlock(OTHER.below(), Blocks.STONE);
        // A change, so that this save writes the chunk and starts its pause.
        helper.setBlock(OTHER, Blocks.GLASS);
        helper.setBlock(OTHER, Blocks.AIR);
        server.saveAllChunks(true, false, false);
        Moves.put(helper, OTHER, item, alice);
        server.saveAllChunks(true, false, false);
        var vault = DeviceVault.get(server);
        helper.assertTrue(vault.info(id).data().hasItems(), "forgotten although the chunk was not written");
        server.saveAllChunks(true, true, false);
        helper.assertTrue(!vault.info(id).data().hasItems(), "kept after the chunk was written");
        done(helper, List.of(alice), AT, OTHER);
    }

    /** A machine brought to a place where another vanished does not get that one's book. */
    @GameTest(template = EMPTY_STRUCTURE)
    public void aBroughtFaxMachineTakesNoFaxesLeftBehind(GameTestHelper helper) {
        var alice = join(helper, "rob-left-a", GameType.SURVIVAL);
        var bob = join(helper, "rob-left-b", GameType.SURVIVAL);
        var library = FaxData.get(helper.getLevel().getServer()).library();
        helper.setBlock(AT.below(), Blocks.STONE);
        helper.setBlock(OTHER.below(), Blocks.STONE);
        Devices.place(helper, OTHER, ModContent.FAX_MACHINE, bob);
        ((Container) helper.getLevel().getBlockEntity(helper.absolutePos(OTHER))).setItem(0,
                new ItemStack(Items.PAPER, 5));
        var brought = Moves.take(helper, OTHER);
        helper.assertTrue(brought.get(DevicePointer.TYPE) != null, "no configured machine");
        Devices.place(helper, AT, ModContent.FAX_MACHINE, alice);
        addContact(helper, alice, "Private");
        vanish(helper, AT);
        Moves.put(helper, AT, brought, bob);
        var book = library.find(FaxLibrary.key(Network.pos(helper, AT)));
        helper.assertTrue(book == null || book.contacts().isEmpty(), "the last owner's book was taken over");
        var kept = library.keys().stream()
                .filter(each -> each.startsWith("kept " + FaxLibrary.key(Network.pos(helper, AT)) + " ")
                        && !library.find(each).contacts().isEmpty()).toList();
        helper.assertTrue(!kept.isEmpty(), "the last owner's book was deleted");
        kept.forEach(library::remove);
        ((Container) helper.getLevel().getBlockEntity(helper.absolutePos(AT))).clearContent();
        done(helper, List.of(alice, bob), AT, OTHER);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void aLockerWhichVanishedLeavesNothingForTheNext(GameTestHelper helper) {
        var alice = join(helper, "rob-gone-a", GameType.SURVIVAL);
        var bob = join(helper, "rob-gone-b", GameType.SURVIVAL);
        var first = stocked(helper, AT, alice);
        first.entry().book.keep(0, true);
        var key = Network.service(helper).lockers().key(first);
        first.contents().clear();
        vanish(helper, AT);
        Devices.place(helper, AT, ModContent.LOCKER, bob);
        var next = locker(helper, AT);
        helper.assertTrue(!next.entry().book.anyUsed(), "the codes of the last owner stayed");
        helper.assertTrue(!key.equals(Network.service(helper).lockers().key(next)), "the key stayed");
        done(helper, List.of(alice, bob), AT);
    }

    /** Runs with the vault's file impossible to write, as on a full disk. */
    private static void unwritable(GameTestHelper helper, Runnable work) {
        var blocker = helper.getLevel().getServer().getWorldPath(LevelResource.ROOT)
                .resolve("data").resolve(TrunklineMod.ID).resolve("devices.dat.tmp");
        try {
            Files.createDirectories(blocker.resolve("x"));
            try {
                work.run();
            } finally {
                Files.delete(blocker.resolve("x"));
                Files.delete(blocker);
            }
        } catch (IOException e) {
            throw new AssertionError(e);
        }
    }

    /** An explosion or a wither asks for the drops before the block is gone, so the item is made first. */
    @GameTest(template = EMPTY_STRUCTURE)
    public void aFailedWriteNeitherDoublesGoodsNorLosesCodes(GameTestHelper helper) {
        var alice = join(helper, "rob-full-a", GameType.SURVIVAL);
        stocked(helper, AT, alice);
        unwritable(helper, () -> helper.getLevel().destroyBlock(helper.absolutePos(AT), true));
        helper.assertTrue(diamonds(helper, AT) == 3, "the goods did not fall out");
        var items = drops(helper, AT).stream().filter(e -> e.getItem().is(ModContent.LOCKER.asItem())).toList();
        helper.assertTrue(items.size() == 1, "one locker: " + items);
        Moves.put(helper, OTHER, items.getFirst().getItem(), alice);
        var next = locker(helper, OTHER);
        helper.assertTrue(next.contents().count(0) == 0, "the goods are there twice");
        helper.assertTrue(next.entry().book.used(0) && next.entry().book.code(0).equals("4444"), "code lost");
        done(helper, List.of(alice), AT, OTHER);
    }

    private static void addContact(GameTestHelper helper, Players.Recorder player, String name) {
        player.standAt(helper, AT.south());
        helper.useBlock(AT, player);
        var outcome = FaxScreens.act(player, new FaxAction.SaveContact(name, "201@a.craft"));
        helper.assertTrue(outcome.key().endsWith(".saved"), "contact: " + outcome.key());
        player.closeContainer();
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void faxesOfAMachineWhichCannotBeKeptAreNotDeleted(GameTestHelper helper) {
        var alice = join(helper, "rob-fax-a", GameType.SURVIVAL);
        var bob = join(helper, "rob-fax-b", GameType.SURVIVAL);
        var library = FaxData.get(helper.getLevel().getServer()).library();
        var key = FaxLibrary.key(Network.pos(helper, AT));
        helper.setBlock(AT.below(), Blocks.STONE);
        Devices.place(helper, AT, ModContent.FAX_MACHINE, alice);
        var name = "Full " + UUID.randomUUID().toString().substring(0, 8);
        helper.assertTrue(library.inbox(key, 16).store(new ReceivedFax(name, "201@a.craft", "200@a.craft",
                new FaxDocument(name, List.of("hello")), 0, 0, false)), "no fax arrived");
        unwritable(helper, () -> helper.getLevel().destroyBlock(helper.absolutePos(AT), true));
        var kept = library.keys().stream().filter(each -> each.startsWith("kept ")
                && library.find(each).received().stream().anyMatch(f -> f.document().title().equals(name))).toList();
        helper.assertTrue(kept.size() == 1, "the faxes are gone: " + kept);
        library.remove(kept.getFirst());
        drops(helper, AT).forEach(ItemEntity::discard);

        // And one which vanished: the next machine there, of somebody else, starts empty.
        Devices.place(helper, AT, ModContent.FAX_MACHINE, alice);
        addContact(helper, alice, "Vanished");
        vanish(helper, AT);
        Moves.put(helper, AT, new ItemStack(ModContent.FAX_MACHINE), bob);
        var book = library.find(key);
        helper.assertTrue(book == null || book.contacts().isEmpty(), "the last owner's book was taken over");
        library.keys().stream().filter(each -> each.startsWith("kept ")).toList().forEach(library::remove);
        done(helper, List.of(alice, bob), AT);
    }
}
