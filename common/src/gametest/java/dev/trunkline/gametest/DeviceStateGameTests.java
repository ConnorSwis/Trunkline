package dev.trunkline.gametest;

import static dev.trunkline.gametest.GameTests.EMPTY_STRUCTURE;

import dev.trunkline.mod.ModContent;
import dev.trunkline.mod.block.DeviceStates;
import dev.trunkline.mod.locker.LockerBlockEntity;
import dev.trunkline.mod.device.DevicePointer;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

/** Network devices drop with their state (internet contract section 14). */
public final class DeviceStateGameTests {
    private static final byte[] PASSWORD = "hunter22".getBytes(StandardCharsets.UTF_8);
    private static final BlockPos FIRST = new BlockPos(1, 2, 1);
    private static final BlockPos SECOND = new BlockPos(4, 2, 1);
    private static final BlockPos THIRD = new BlockPos(4, 2, 4);

    /** Places the stack on top of a floor block, as a player does. */
    private static void place(GameTestHelper helper, ServerPlayer player, BlockPos pos, ItemStack stack) {
        var floor = pos.below();
        helper.setBlock(floor, Blocks.STONE);
        player.setItemInHand(InteractionHand.MAIN_HAND, stack);
        var at = helper.absolutePos(floor);
        stack.useOn(new UseOnContext(player, InteractionHand.MAIN_HAND,
                new BlockHitResult(Vec3.atCenterOf(at), Direction.UP, at, false)));
    }

    /** Breaks as a player (and a turtle) does, and takes the dropped items out of the world. */
    private static ItemStack destroy(GameTestHelper helper, ServerPlayer player, BlockPos pos) {
        player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.DIAMOND_PICKAXE));
        player.gameMode.destroyBlock(helper.absolutePos(pos));
        return collect(helper, pos);
    }

    private static ItemStack collect(GameTestHelper helper, BlockPos pos) {
        var drops = helper.getLevel().getEntitiesOfClass(ItemEntity.class,
                new AABB(helper.absolutePos(pos)).inflate(1.5));
        helper.assertTrue(drops.size() == 1, "one item expected, found " + drops);
        var stack = drops.getFirst().getItem().copy();
        drops.getFirst().discard();
        return stack;
    }

    private static Players.Recorder player(GameTestHelper helper, String name) {
        var player = Players.join(helper, name, new BlockPos(3, 2, 6));
        player.setGameMode(GameType.SURVIVAL);
        return player;
    }

    private static void configure(GameTestHelper helper, Block block, BlockPos pos) {
        var service = Network.service(helper);
        var node = Network.pos(helper, pos);
        if (block == ModContent.ROUTER) service.engine().router(node).setName("home");
        else if (block == ModContent.NETWORK_SWITCH) service.changeSettings(node, Map.of("name", "attic"));
        else if (block == ModContent.ACCESS_POINT) service.changeSettings(node, Map.of("ssid", "cafe", "key", "sesame"));
        else if (block == ModContent.RADIO_TOWER) service.changeSettings(node, Map.of("channel", "north"));
        else service.engine().setDevicePassword(node, PASSWORD);
    }

    private static String meaning(GameTestHelper helper, Block block, BlockPos pos) {
        var engine = Network.engine(helper);
        var node = Network.pos(helper, pos);
        var attributes = new java.util.TreeMap<>(Network.node(helper, pos).attributes());
        var name = block == ModContent.ROUTER ? engine.router(node).name() : "";
        return attributes + " " + name + " " + engine.hasDevicePassword(node) + " " + engine.deviceId(node);
    }

    private static List<Block> types() {
        return List.of(ModContent.ROUTER, ModContent.NETWORK_SWITCH, ModContent.ACCESS_POINT, ModContent.RADIO_TOWER,
                ModContent.BACKBONE_TERMINAL, ModContent.NETWORK_INTERFACE, ModContent.REGISTRY_NODE);
    }

    private static void head(GameTestHelper helper, BlockPos pos, boolean shown, String when) {
        var state = helper.getBlockState(pos);
        helper.assertTrue(state.getValue(DeviceStates.TOP) == shown, when + ": " + pos + " is " + state);
    }

    /** The antennas of a radio tower are on its top mast only; its cabinet never carries any. */
    @GameTest(template = EMPTY_STRUCTURE)
    public void theAntennasOfATowerAreOnItsTopMastOnly(GameTestHelper helper) {
        var base = new BlockPos(2, 1, 2);
        var first = base.above();
        var second = base.above(2);
        var third = base.above(3);
        helper.setBlock(base, ModContent.RADIO_TOWER);
        helper.assertTrue(!helper.getBlockState(base).hasProperty(DeviceStates.TOP), "a cabinet with antennas");
        helper.setBlock(first, ModContent.TOWER_MAST);
        head(helper, first, true, "one mast");
        helper.setBlock(second, ModContent.TOWER_MAST);
        helper.setBlock(third, ModContent.TOWER_MAST);
        head(helper, first, false, "three masts");
        head(helper, second, false, "three masts");
        head(helper, third, true, "three masts");
        helper.destroyBlock(third);
        head(helper, first, false, "top broken");
        head(helper, second, true, "top broken");
        helper.destroyBlock(first);
        head(helper, second, true, "middle broken");
        Network.clear(helper, base, second);
        helper.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void everyNetworkDeviceMeansTheSameElsewhere(GameTestHelper helper) {
        var player = player(helper, "mover");
        try {
            for (var block : types()) {
                place(helper, player, FIRST, new ItemStack(block));
                configure(helper, block, FIRST);
                var before = meaning(helper, block, FIRST);
                var item = destroy(helper, player, FIRST);
                helper.assertTrue(item.has(DevicePointer.TYPE) && item.get(DataComponents.MAX_STACK_SIZE) == 1,
                        block + " did not keep its state: " + item);
                place(helper, player, SECOND, item);
                helper.assertTrue(meaning(helper, block, SECOND).equals(before),
                        block + " changed: " + before + " became " + meaning(helper, block, SECOND));
                Network.clear(helper, SECOND);
            }
        } finally {
            player.leave();
        }
        helper.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void anUntouchedDeviceDropsPlain(GameTestHelper helper) {
        var player = player(helper, "plain");
        try {
            for (var block : types()) {
                place(helper, player, FIRST, new ItemStack(block));
                var item = destroy(helper, player, FIRST);
                helper.assertTrue(!item.has(DevicePointer.TYPE) && item.getMaxStackSize() > 1,
                        block + " is not plain: " + item.getComponentsPatch());
            }
        } finally {
            player.leave();
        }
        helper.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void aCopiedItemPlacesABlankDevice(GameTestHelper helper) {
        var player = player(helper, "copier");
        try {
            place(helper, player, FIRST, new ItemStack(ModContent.NETWORK_SWITCH));
            configure(helper, ModContent.NETWORK_SWITCH, FIRST);
            // Creative mode drops it as well.
            player.setGameMode(GameType.CREATIVE);
            var item = destroy(helper, player, FIRST);
            var copy = item.copy();
            player.setGameMode(GameType.SURVIVAL);
            place(helper, player, SECOND, item);
            place(helper, player, THIRD, copy);
            helper.assertTrue(Network.node(helper, SECOND).attribute("name").equals("attic"), "the original");
            helper.assertTrue(Network.node(helper, THIRD).attribute("name").isEmpty(), "the copy kept the name");
        } finally {
            player.leave();
        }
        Network.clear(helper, SECOND, THIRD);
        helper.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void anExplosionDropsAConfiguredDevice(GameTestHelper helper) {
        var player = player(helper, "miner");
        try {
            place(helper, player, THIRD, new ItemStack(ModContent.ROUTER));
            configure(helper, ModContent.ROUTER, THIRD);
            var at = Vec3.atCenterOf(helper.absolutePos(THIRD.above()));
            helper.getLevel().explode(null, at.x, at.y, at.z, 2.0F, Level.ExplosionInteraction.TNT);
            helper.assertTrue(helper.getBlockState(THIRD).isAir(), "the router survived");
            var items = helper.getLevel().getEntitiesOfClass(ItemEntity.class,
                    new AABB(helper.absolutePos(THIRD)).inflate(3), entity -> entity.getItem().is(ModContent.ROUTER.asItem()));
            helper.assertTrue(items.size() == 1 && items.getFirst().getItem().has(DevicePointer.TYPE),
                    "drops: " + items);
            items.getFirst().discard();
        } finally {
            player.leave();
        }
        helper.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void aBackboneLinkFollowsTheTerminalWhichMoved(GameTestHelper helper) {
        var player = player(helper, "linker");
        try {
            var service = Network.service(helper);
            place(helper, player, FIRST, new ItemStack(ModContent.BACKBONE_TERMINAL));
            place(helper, player, THIRD, new ItemStack(ModContent.BACKBONE_TERMINAL));
            var first = Network.pos(helper, FIRST);
            var third = Network.pos(helper, THIRD);
            service.changeSettings(first, Map.of("pair", third.toString()));
            service.changeSettings(third, Map.of("pair", first.toString()));
            place(helper, player, SECOND, destroy(helper, player, FIRST));
            var second = Network.pos(helper, SECOND);
            helper.assertTrue(Network.node(helper, THIRD).attribute("pair").equals(second.toString()), "partner");
            helper.assertTrue(Network.node(helper, SECOND).attribute("pair").equals(third.toString()), "moved");
        } finally {
            player.leave();
        }
        Network.clear(helper, SECOND, THIRD);
        helper.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 100)
    public void aClonedDeviceIsBlank(GameTestHelper helper) {
        var player = player(helper, "cloner");
        try {
            place(helper, player, FIRST, new ItemStack(ModContent.ACCESS_POINT));
            configure(helper, ModContent.ACCESS_POINT, FIRST);
        } finally {
            player.leave();
        }
        helper.setBlock(SECOND.below(), Blocks.STONE);
        var from = helper.absolutePos(FIRST);
        var to = helper.absolutePos(SECOND);
        var server = helper.getLevel().getServer();
        server.getCommands().performPrefixedCommand(
                server.createCommandSourceStack().withLevel(helper.getLevel()).withSuppressedOutput(),
                "clone %d %d %d %d %d %d %d %d %d".formatted(from.getX(), from.getY(), from.getZ(), from.getX(),
                        from.getY(), from.getZ(), to.getX(), to.getY(), to.getZ()));
        helper.runAfterDelay(3, () -> {
            helper.assertTrue(Network.node(helper, FIRST).attribute("ssid").equals("cafe"), "the original");
            var copy = Network.node(helper, SECOND);
            helper.assertTrue(!copy.attribute("ssid").equals("cafe") && copy.attribute("key").isEmpty(),
                    "the copy: " + copy.attributes().keySet());
            Network.clear(helper, FIRST, SECOND);
            helper.succeed();
        });
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void anUneditedAccessPointWhoseNameAClientChoseKeepsIt(GameTestHelper helper) {
        var player = player(helper, "roamer");
        try {
            place(helper, player, FIRST, new ItemStack(ModContent.ACCESS_POINT));
            var engine = Network.engine(helper);
            var name = Network.node(helper, FIRST).attribute("ssid");
            engine.attachWireless(9911, "wlan0", engine.newDeviceId(), Network.pos(helper, FIRST));
            engine.configureWireless(9911, "wlan0", name, "");
            engine.detachNic(9911, "wlan0");
            var item = destroy(helper, player, FIRST);
            helper.assertTrue(item.has(DevicePointer.TYPE), "the name was not kept: " + item);
            place(helper, player, SECOND, item);
            helper.assertTrue(Network.node(helper, SECOND).attribute("ssid").equals(name),
                    "renamed to " + Network.node(helper, SECOND).attribute("ssid"));
        } finally {
            player.leave();
        }
        Network.clear(helper, SECOND);
        helper.succeed();
    }

    private static LockerBlockEntity locker(GameTestHelper helper, BlockPos pos) {
        return (LockerBlockEntity) helper.getLevel().getBlockEntity(helper.absolutePos(pos));
    }

    /** As after a crash which saved the vault and the player but not the chunk: the old block stands again. */
    private static void lockerLeftByACrash(GameTestHelper helper, boolean withId) {
        var player = player(helper, "crasher");
        try {
            place(helper, player, FIRST, new ItemStack(ModContent.LOCKER));
            locker(helper, FIRST).contents().rows.set(0, new ItemStack(Items.DIAMOND, 3));
            var level = helper.getLevel();
            var at = helper.absolutePos(FIRST);
            var state = level.getBlockState(at);
            var saved = level.getBlockEntity(at).saveWithFullMetadata(level.registryAccess());
            var item = destroy(helper, player, FIRST);
            if (!withId) saved.remove("device");
            level.setBlock(at, state, Block.UPDATE_ALL);
            level.getBlockEntity(at).loadWithComponents(saved, level.registryAccess());
            Network.service(helper).reconcile(level, new ChunkPos(at));
            place(helper, player, SECOND, item);
            helper.assertTrue(locker(helper, FIRST).contents().count(0) == 3, "the block keeps its goods");
            helper.assertTrue(locker(helper, SECOND).contents().count(0) == 0, "the goods were doubled");
        } finally {
            player.leave();
        }
        locker(helper, FIRST).contents().clear();
        Network.clear(helper, FIRST, SECOND);
        helper.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void aLockerLeftByACrashWinsOverItsRecord(GameTestHelper helper) {
        lockerLeftByACrash(helper, true);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void aLockerSavedWithoutAnIdWinsOverItsRecordToo(GameTestHelper helper) {
        lockerLeftByACrash(helper, false);
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 100)
    public void aClonedLockerIsBlankWithoutBeingUsed(GameTestHelper helper) {
        var player = player(helper, "twin");
        try {
            place(helper, player, FIRST, new ItemStack(ModContent.LOCKER));
        } finally {
            player.leave();
        }
        var level = helper.getLevel();
        var service = Network.service(helper);
        var secret = service.lockers().key(locker(helper, FIRST));
        helper.setBlock(SECOND.below(), Blocks.STONE);
        var from = helper.absolutePos(FIRST);
        var to = helper.absolutePos(SECOND);
        level.getServer().getCommands().performPrefixedCommand(
                level.getServer().createCommandSourceStack().withLevel(level).withSuppressedOutput(),
                "clone %d %d %d %d %d %d %d %d %d".formatted(from.getX(), from.getY(), from.getZ(), from.getX(),
                        from.getY(), from.getZ(), to.getX(), to.getY(), to.getZ()));
        helper.runAfterDelay(10, () -> {
            var original = locker(helper, FIRST);
            var copy = locker(helper, SECOND);
            helper.assertTrue(secret.equals(service.lockers().key(original)), "the original");
            helper.assertTrue(!secret.equals(service.lockers().key(copy)), "the copy kept the key");
            Network.clear(helper, FIRST, SECOND);
            helper.succeed();
        });
    }

    private static final String TURTLE = """
            turtle.select(1)
            local dug, why = turtle.dig()
            local item = turtle.getItemDetail(1)
            turtle.turnRight()
            local placed = turtle.place()
            os.setComputerLabel(tostring(dug) .. ' ' .. tostring(item and item.name) .. ' ' .. tostring(placed))
            """;

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = LuaPacing.TIMEOUT_TICKS)
    public void aTurtleDigsAndPlacesADeviceWithItsState(GameTestHelper helper) {
        var turtle = new BlockPos(3, 2, 3);
        var router = turtle.north();
        var placed = turtle.east();
        var player = player(helper, "herder");
        try {
            place(helper, player, router, new ItemStack(ModContent.ROUTER));
            configure(helper, ModContent.ROUTER, router);
        } finally {
            player.leave();
        }
        var upgrade = new CompoundTag();
        upgrade.putString("id", "minecraft:diamond_pickaxe");
        var tag = new CompoundTag();
        tag.put("LeftUpgrade", upgrade);
        TestComputers.boot(helper, turtle, "turtle_normal", TURTLE, tag);
        LuaPacing.succeedWhen(helper, () -> {
            Network.expectLabel(helper, turtle, "true trunkline:router true");
            helper.assertTrue(Network.engine(helper).router(Network.pos(helper, placed)).name().equals("home"),
                    "the name was lost");
            Network.clear(helper, placed);
        });
    }
}
