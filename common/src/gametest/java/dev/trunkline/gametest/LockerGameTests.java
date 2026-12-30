package dev.trunkline.gametest;

import static dev.trunkline.gametest.GameTests.EMPTY_STRUCTURE;

import dev.trunkline.core.addr.Cidr;
import dev.trunkline.mod.ModContent;
import dev.trunkline.mod.locker.LockerAction;
import dev.trunkline.mod.locker.LockerBlockEntity;
import dev.trunkline.mod.locker.LockerContents;
import dev.trunkline.mod.locker.LockerMenu;
import dev.trunkline.mod.locker.LockerScreens;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.entity.HopperBlockEntity;
import net.minecraft.world.phys.AABB;

/** The locker. */
public final class LockerGameTests {
    private static final BlockPos AT = new BlockPos(3, 2, 2);
    private static final BlockPos OTHER = new BlockPos(6, 2, 2);

    private static Players.Recorder join(GameTestHelper helper, String name) {
        var player = Players.join(helper, name, new BlockPos(3, 2, 4));
        player.setGameMode(GameType.SURVIVAL);
        return player;
    }

    private static LockerBlockEntity locker(GameTestHelper helper, BlockPos pos) {
        return (LockerBlockEntity) helper.getLevel().getBlockEntity(helper.absolutePos(pos));
    }

    private static LockerBlockEntity place(GameTestHelper helper, BlockPos pos, Players.Recorder owner) {
        Devices.place(helper, pos, ModContent.LOCKER, owner);
        return locker(helper, pos);
    }

    /** Puts things into a slot (from 1) and gives it the code, as the owner does. */
    private static void fill(LockerBlockEntity locker, int slot, String code, ItemStack stack) {
        locker.contents().rows.set((slot - 1) * LockerContents.ROW, stack);
        locker.setCode(slot - 1, code);
        locker.stored();
    }

    private static String type(Players.Recorder player, LockerBlockEntity locker, String code) {
        return LockerScreens.perform(player, locker, new LockerAction.Code(code));
    }

    /** Types the code and gives the menu which opened. */
    private static LockerMenu open(GameTestHelper helper, Players.Recorder player, LockerBlockEntity locker,
            String code) {
        var message = type(player, locker, code);
        helper.assertTrue(message == null && player.containerMenu instanceof LockerMenu, "not opened: " + message);
        return (LockerMenu) player.containerMenu;
    }

    private static void says(GameTestHelper helper, String expected, String actual) {
        helper.assertTrue(expected.equals(actual), "expected " + expected + ", got " + actual);
    }

    private static void done(GameTestHelper helper, List<Players.Recorder> players, BlockPos... blocks) {
        players.forEach(Players.Recorder::leave);
        for (var pos : blocks) {
            if (helper.getLevel().getBlockEntity(helper.absolutePos(pos)) instanceof LockerBlockEntity locker) {
                locker.contents().clear();
            }
        }
        Network.clear(helper, blocks);
        helper.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void aVisitorTakesAndClosingItEmptyFreesTheSlot(GameTestHelper helper) {
        var alice = join(helper, "loc-take-a");
        var bob = join(helper, "loc-take-b");
        var locker = place(helper, AT, alice);
        fill(locker, 1, "1234", new ItemStack(Items.DIAMOND, 3));
        bob.getInventory().setItem(0, new ItemStack(Items.DIRT, 5));

        var menu = open(helper, bob, locker, "1234");
        helper.assertTrue(!menu.getSlot(1).mayPlace(new ItemStack(Items.DIRT)), "a visitor only takes");
        // Shift-clicking the own hotbar puts nothing in.
        for (int i = LockerContents.ROW; i < menu.slots.size(); i++) menu.clicked(i, 0, ClickType.QUICK_MOVE, bob);
        helper.assertTrue(locker.contents().count(0) == 3, "put in: " + locker.contents().count(0));
        menu.clicked(0, 0, ClickType.QUICK_MOVE, bob);
        helper.assertTrue(bob.getInventory().countItem(Items.DIAMOND) == 3, "bob has them");
        bob.closeContainer();

        helper.assertTrue(!locker.entry().book.used(0), "the slot is free again");
        says(helper, "no_code", type(bob, locker, "1234"));
        done(helper, List.of(alice, bob), AT);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void aKeptCodeStaysAndItsHolderMayPutThingsIn(GameTestHelper helper) {
        var alice = join(helper, "loc-keep-a");
        var bob = join(helper, "loc-keep-b");
        var locker = place(helper, AT, alice);
        fill(locker, 2, "2222", new ItemStack(Items.EMERALD, 2));
        says(helper, "", LockerScreens.perform(alice, locker, new LockerAction.Keep(2, true)));

        var menu = open(helper, bob, locker, "2222");
        menu.clicked(0, 0, ClickType.QUICK_MOVE, bob);
        bob.closeContainer();
        helper.assertTrue(locker.entry().book.used(1), "kept");

        bob.getInventory().clearContent();
        bob.getInventory().setItem(0, new ItemStack(Items.STICK, 4));
        menu = open(helper, bob, locker, "2222");
        for (int i = LockerContents.ROW; i < menu.slots.size(); i++) menu.clicked(i, 0, ClickType.QUICK_MOVE, bob);
        bob.closeContainer();
        helper.assertTrue(locker.contents().count(1) == 4, "put in: " + locker.contents().count(1));
        done(helper, List.of(alice, bob), AT);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void eachCodeOpensItsOwnSlotAndOnePlayerAtATime(GameTestHelper helper) {
        var alice = join(helper, "loc-two-a");
        var bob = join(helper, "loc-two-b");
        var carol = join(helper, "loc-two-c");
        var locker = place(helper, AT, alice);
        fill(locker, 1, "1111", new ItemStack(Items.DIAMOND, 1));
        fill(locker, 6, "6666", new ItemStack(Items.GOLD_INGOT, 1));
        says(helper, "taken", LockerScreens.perform(alice, locker, new LockerAction.SetCode(6, "1111")));

        var first = open(helper, bob, locker, "1111");
        helper.assertTrue(first.row() == 0 && first.getSlot(0).getItem().is(Items.DIAMOND), "bob's slot");
        says(helper, "busy", type(carol, locker, "1111"));
        var second = open(helper, carol, locker, "6666");
        helper.assertTrue(second.row() == 5 && second.getSlot(0).getItem().is(Items.GOLD_INGOT), "carol's slot");
        bob.closeContainer();
        carol.closeContainer();
        helper.assertTrue(locker.entry().book.used(0) && locker.entry().book.used(5), "nothing was taken");
        done(helper, List.of(alice, bob, carol), AT);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void fiveWrongCodesLockTheKeypadForAllButTheOwner(GameTestHelper helper) {
        var alice = join(helper, "loc-wrong-a");
        var bob = join(helper, "loc-wrong-b");
        var carol = join(helper, "loc-wrong-c");
        var locker = place(helper, AT, alice);
        fill(locker, 1, "1234", new ItemStack(Items.DIAMOND, 1));
        for (int i = 0; i < 5; i++) says(helper, "no_code", type(bob, locker, "000" + i));
        says(helper, "locked", type(bob, locker, "1234"));
        says(helper, "locked", type(carol, locker, "1234"));
        open(helper, alice, locker, "1234");
        alice.closeContainer();
        done(helper, List.of(alice, bob, carol), AT);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void closingWithAFullInventoryLosesNothing(GameTestHelper helper) {
        var alice = join(helper, "loc-full-a");
        var bob = join(helper, "loc-full-b");
        var locker = place(helper, AT, alice);
        fill(locker, 1, "1234", new ItemStack(Items.DIAMOND, 3));
        for (int i = 0; i < bob.getInventory().items.size(); i++) {
            bob.getInventory().items.set(i, new ItemStack(Items.COBBLESTONE, 64));
        }
        var menu = open(helper, bob, locker, "1234");
        menu.clicked(0, 0, ClickType.QUICK_MOVE, bob);
        helper.assertTrue(locker.contents().count(0) == 3, "shift-click with no room takes nothing");
        menu.clicked(0, 0, ClickType.PICKUP, bob);
        helper.assertTrue(menu.getCarried().getCount() == 3, "carried");
        bob.closeContainer();
        helper.assertTrue(locker.contents().count(0) == 3, "back in the slot: " + locker.contents().count(0));
        helper.assertTrue(locker.entry().book.used(0), "the code still works");
        var fallen = helper.getLevel().getEntitiesOfClass(ItemEntity.class,
                new AABB(helper.absolutePos(AT)).inflate(4), e -> e.getItem().is(Items.DIAMOND));
        helper.assertTrue(fallen.isEmpty(), "on the floor: " + fallen);
        done(helper, List.of(alice, bob), AT);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void aSlotOpenOnTheCursorStaysAndOwnThingsStayTheirs(GameTestHelper helper) {
        var alice = join(helper, "loc-held-a");
        var bob = join(helper, "loc-held-b");
        var locker = place(helper, AT, alice);
        fill(locker, 1, "1234", new ItemStack(Items.DIAMOND, 3));
        var menu = open(helper, bob, locker, "1234");
        menu.clicked(0, 0, ClickType.PICKUP, bob);
        says(helper, "busy", LockerScreens.perform(alice, locker, new LockerAction.Free(1)));
        bob.closeContainer();

        // Something of bob's own on the cursor does not end up in the owner's locker.
        bob.getInventory().clearContent();
        bob.getInventory().setItem(0, new ItemStack(Items.DIRT, 5));
        fill(locker, 2, "2222", new ItemStack(Items.EMERALD, 1));
        menu = open(helper, bob, locker, "2222");
        for (int i = LockerContents.ROW; i < menu.slots.size(); i++) {
            if (menu.getSlot(i).getItem().is(Items.DIRT)) menu.clicked(i, 0, ClickType.PICKUP, bob);
        }
        helper.assertTrue(menu.getCarried().is(Items.DIRT), "carried: " + menu.getCarried());
        bob.closeContainer();
        helper.assertTrue(locker.contents().count(1) == 1, "the dirt went into the locker");
        helper.assertTrue(bob.getInventory().countItem(Items.DIRT) == 5, "bob keeps his dirt");
        done(helper, List.of(alice, bob), AT);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void theOwnerFillsAFreeSlotAndItGetsACode(GameTestHelper helper) {
        var alice = join(helper, "loc-fill-a");
        var bob = join(helper, "loc-fill-b");
        var locker = place(helper, AT, alice);
        says(helper, "denied", LockerScreens.perform(bob, locker, new LockerAction.Open(3)));
        says(helper, "denied", LockerScreens.perform(bob, locker, new LockerAction.SetCode(3, "1234")));

        helper.assertTrue(LockerScreens.perform(alice, locker, new LockerAction.Open(3)) == null, "opened");
        alice.closeContainer();
        helper.assertTrue(!locker.entry().book.used(2), "closed empty: still free");

        alice.getInventory().setItem(0, new ItemStack(Items.APPLE, 7));
        LockerScreens.perform(alice, locker, new LockerAction.Open(3));
        var menu = alice.containerMenu;
        for (int i = LockerContents.ROW; i < menu.slots.size(); i++) menu.clicked(i, 0, ClickType.QUICK_MOVE, alice);
        alice.closeContainer();
        var code = locker.entry().book.code(2);
        helper.assertTrue(code.matches("\\d{4}"), "code " + code);
        open(helper, bob, locker, code).clicked(0, 0, ClickType.QUICK_MOVE, bob);
        bob.closeContainer();
        helper.assertTrue(bob.getInventory().countItem(Items.APPLE) == 7, "bob has them");
        done(helper, List.of(alice, bob), AT);
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 200)
    public void aBrokenLockerKeepsThingsCodesAndOwnerAndHoppersGetNothing(GameTestHelper helper) {
        var alice = join(helper, "loc-move-a");
        var bob = join(helper, "loc-move-b");
        helper.setBlock(AT.below(), Blocks.HOPPER);
        var locker = place(helper, AT, alice);
        helper.setBlock(AT.above(), Blocks.HOPPER);
        var above = (HopperBlockEntity) helper.getLevel().getBlockEntity(helper.absolutePos(AT.above()));
        var below = (HopperBlockEntity) helper.getLevel().getBlockEntity(helper.absolutePos(AT.below()));
        above.setItem(0, new ItemStack(Items.STICK, 3));
        fill(locker, 4, "4444", new ItemStack(Items.DIAMOND, 3));
        var absolute = helper.absolutePos(AT);
        var state = helper.getBlockState(AT);
        bob.messages.clear();
        helper.assertTrue(state.getDestroyProgress(bob, helper.getLevel(), absolute) == 0, "a stranger");
        helper.assertTrue(!bob.messages.isEmpty(), "told why");
        helper.assertTrue(state.getDestroyProgress(alice, helper.getLevel(), absolute) > 0, "the owner");

        helper.startSequence()
                .thenExecuteAfter(30, () -> {
                    helper.assertTrue(below.isEmpty(), "a hopper took something");
                    helper.assertTrue(above.getItem(0).getCount() == 3, "a hopper put something in");
                    // A removed hopper spills what is in it, and those sticks would count as drops of the locker.
                    above.clearContent();
                    helper.setBlock(AT.above(), Blocks.AIR);
                    helper.setBlock(AT.below(), Blocks.AIR);
                    var item = Moves.take(helper, AT);
                    Moves.put(helper, OTHER, item, bob);
                    var moved = locker(helper, OTHER);
                    helper.assertTrue(alice.getUUID().equals(moved.owner()), "owner");
                    helper.assertTrue(moved.entry().book.code(3).equals("4444"), "code");
                    helper.assertTrue(moved.contents().count(3) == 3, "things");
                    // The same item again, out of date: an empty locker.
                    Moves.put(helper, AT, item, bob);
                    var copy = locker(helper, AT);
                    helper.assertTrue(copy.contents().count(3) == 0, "doubled");
                    helper.assertTrue(!copy.entry().book.anyUsed(), "a copy has no codes");
                    done(helper, List.of(alice, bob), AT, OTHER);
                });
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void anUntouchedLockerDropsPlain(GameTestHelper helper) {
        var alice = join(helper, "loc-plain-a");
        place(helper, AT, alice);
        var around = new net.minecraft.world.phys.AABB(helper.absolutePos(AT)).inflate(2);
        helper.getLevel().destroyBlock(helper.absolutePos(AT), true);
        var drops = helper.getLevel().getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class, around);
        var plain = drops.stream().map(net.minecraft.world.entity.item.ItemEntity::getItem)
                .filter(s -> s.is(ModContent.LOCKER.asItem())).toList();
        helper.assertTrue(plain.size() == 1 && plain.getFirst().get(dev.trunkline.mod.device.DevicePointer.TYPE) == null,
                "plain: " + plain);
        drops.forEach(net.minecraft.world.entity.item.ItemEntity::discard);
        done(helper, List.of(alice), AT);
    }

    // ---- computers ----

    private static final String ATTACHED = """
            local lockers = require("trunkline.locker")
            local ok, err = pcall(function()
              local found = assert(peripheral.find("trunkline_locker"), "no locker")
              local l = assert(lockers.wrap(peripheral.getName(found)))
              local chest = assert(peripheral.find("minecraft:chest"), "no chest")
              assert(l.load(1, peripheral.getName(chest), 1, 2) == 2, "load")
              assert(l.setCode(1, "2468") == "2468", "setCode")
              assert(l.find("2468") == 1, "find")
              assert(l.slots()[1].items[1].count == 2, "items")
              local nothing, why = l.clearCode(1)
              assert(nothing == nil and why == "not_empty", "clearCode " .. tostring(why))
              os.setComputerLabel("ready")
              local what
              repeat
                local _, _, slot, event = os.pullEvent("trunkline_locker")
                what = event .. slot
              until event == "emptied"
              os.setComputerLabel(what)
              while l.slots() do sleep(0.2) end
              local _, code = l.slots()
              os.setComputerLabel("off " .. code)
            end)
            if not ok then os.setComputerLabel(tostring(err)) end
            """;

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = LuaPacing.TIMEOUT_TICKS)
    public void anAttachedComputerLoadsSetsCodesAndHearsOfIt(GameTestHelper helper) {
        var alice = join(helper, "loc-lua-a");
        var bob = join(helper, "loc-lua-b");
        var computer = AT.west();
        var chest = computer.west();
        helper.setBlock(chest, Blocks.CHEST);
        ((ChestBlockEntity) helper.getLevel().getBlockEntity(helper.absolutePos(chest)))
                .setItem(0, new ItemStack(Items.BREAD, 5));
        var locker = place(helper, AT, alice);
        helper.assertTrue(!LockerScreens.view(alice, locker, "", 0, false).attached(), "a new locker is closed");
        says(helper, "", LockerScreens.perform(alice, locker, new LockerAction.Attached(true)));
        TestComputers.boot(helper, computer, "computer_advanced", ATTACHED);
        helper.startSequence()
                .thenWaitUntil(LuaPacing.paced(() -> Network.expectLabel(helper, computer, "ready")))
                .thenExecute(() -> {
                    open(helper, bob, locker, "2468").clicked(0, 0, ClickType.QUICK_MOVE, bob);
                    bob.closeContainer();
                    helper.assertTrue(bob.getInventory().countItem(Items.BREAD) == 2, "bob has the bread");
                })
                .thenWaitUntil(LuaPacing.paced(() -> Network.expectLabel(helper, computer, "emptied1")))
                .thenExecute(() -> LockerScreens.perform(alice, locker, new LockerAction.Attached(false)))
                .thenWaitUntil(LuaPacing.paced(() -> Network.expectLabel(helper, computer, "off denied")))
                .thenExecute(() -> {
                    Network.clear(helper, computer, chest);
                    done(helper, List.of(alice, bob), AT);
                });
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = LuaPacing.TIMEOUT_TICKS)
    public void theKeyControlsItOverACableAndAStrangersDoesNot(GameTestHelper helper) {
        var alice = join(helper, "loc-net-a");
        var computer = new BlockPos(0, 2, 2);
        var nic = computer.east();
        var cable = nic.east();
        helper.setBlock(nic, ModContent.NETWORK_INTERFACE);
        helper.setBlock(cable, ModContent.COPPER_CABLE);
        var locker = place(helper, AT, alice);
        var engine = Network.engine(helper);
        engine.builtinHost(Network.pos(helper, AT)).configureStatic("eth0", Cidr.parse("10.7.0.9/24"), null,
                List.of());
        var key = Network.service(helper).lockers().key(locker);
        TestComputers.boot(helper, computer, "computer_advanced", """
                local ok, err = pcall(function()
                  while not trunkline.configure("eth0", { mode = "static", address = "10.7.0.1/24" }) do
                    sleep(0.2)
                  end
                  local lockers = require("trunkline.locker")
                  local stranger = assert(lockers.connect("10.7.0.9", "NOTTHEKEYNOTTHEKEY234567"))
                  local nothing, why = stranger.setCode(1, "1111")
                  assert(nothing == nil and why == "denied", "stranger: " .. tostring(why))
                  local l = assert(lockers.connect("10.7.0.9", "%s"))
                  local code, reason
                  for _ = 1, 20 do
                    code, reason = l.setCode(5, "1357")
                    if code then break end
                    sleep(0.5)
                  end
                  assert(code == "1357", tostring(reason))
                  assert(l.find("1357") == 5 and l.slots()[5].code == nil, "find")
                  os.setComputerLabel("set")
                end)
                if not ok then os.setComputerLabel(tostring(err)) end
                """.formatted(key));
        helper.startSequence()
                .thenWaitUntil(LuaPacing.paced(() -> Network.expectLabel(helper, computer, "set")))
                .thenExecute(() -> {
                    helper.assertTrue("1357".equals(locker.entry().book.code(4)), "the locker's own code");
                    helper.assertTrue(!locker.entry().book.used(0), "the stranger changed nothing");
                    Network.clear(helper, computer, nic, cable);
                    done(helper, List.of(alice), AT);
                });
    }
}
