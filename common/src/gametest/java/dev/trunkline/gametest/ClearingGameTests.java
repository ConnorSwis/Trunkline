package dev.trunkline.gametest;

import static dev.trunkline.gametest.GameTests.EMPTY_STRUCTURE;

import dan200.computercraft.api.peripheral.IComputerAccess;
import dan200.computercraft.api.peripheral.IPeripheral;
import dev.trunkline.mod.ModContent;
import dev.trunkline.mod.block.DeviceBlockEntity;
import dev.trunkline.mod.device.DevicePointer;
import dev.trunkline.mod.device.DeviceVault;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.ContainerLevelAccess;
import net.minecraft.world.inventory.CraftingMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.CraftingInput;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.phys.AABB;

/** Clearing a device which keeps its state (internet contract section 14): crafting, Lua, and who may. */
public final class ClearingGameTests {
    private static final BlockPos DEVICE = new BlockPos(2, 2, 2);
    private static final BlockPos TABLE = new BlockPos(4, 2, 2);

    @GameTest(template = EMPTY_STRUCTURE)
    public void onlyOneEmptyDeviceAloneCanBeCrafted(GameTestHelper helper) {
        var kept = device(false);
        var recipe = recipe(helper, List.of(kept));
        helper.assertTrue(recipe != null, "a device alone does not craft");
        var out = recipe.assemble(input(List.of(kept)), helper.getLevel().registryAccess());
        helper.assertTrue(out.is(kept.getItem()) && out.getCount() == 1 && !out.has(DevicePointer.TYPE),
                "not the blank item: " + out);
        helper.assertTrue(recipe(helper, List.of(device(true))) == null, "a device with things in it crafts");
        helper.assertTrue(recipe(helper, List.of(device(false), device(false))) == null, "two devices craft");
        helper.assertTrue(recipe(helper, List.of(new ItemStack(ModContent.ROUTER))) == null, "a plain item crafts");
        helper.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void theOwnersCraftErasesAndAnotherPlayersIsKept(GameTestHelper helper) {
        var owner = Players.join(helper, "clear-owner", new BlockPos(2, 2, 4));
        var thief = Players.join(helper, "clear-thief", new BlockPos(3, 2, 4));
        var vault = DeviceVault.get(helper.getLevel().getServer());
        try {
            var mine = broken(helper, owner);
            craft(helper, owner, mine);
            var pointer = mine.get(DevicePointer.TYPE);
            helper.assertTrue(vault.info(pointer.id()) == null, "the owner's record stayed");

            var stolen = broken(helper, owner);
            craft(helper, thief, stolen);
            var entry = vault.info(stolen.get(DevicePointer.TYPE).id());
            helper.assertTrue(entry != null && entry.cleared(), "nothing kept for an operator: " + entry);
        } finally {
            owner.leave();
            thief.leave();
        }
        helper.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void aCopiedItemDoesNotClearThePlacedDevice(GameTestHelper helper) {
        var owner = Players.join(helper, "clear-copy", new BlockPos(2, 2, 4));
        try {
            Devices.place(helper, DEVICE, ModContent.ROUTER, owner);
            var node = Network.pos(helper, DEVICE);
            Network.engine(helper).setDevicePassword(node, "kept".getBytes(StandardCharsets.UTF_8));
            var vault = DeviceVault.get(helper.getLevel().getServer());
            var pointer = vault.pointer(helper.getLevel().getBlockEntity(helper.absolutePos(DEVICE)));
            helper.assertTrue(pointer != null, "a configured router has no pointer");
            craft(helper, owner, DeviceVault.stack(ModContent.ROUTER, pointer));
            var entry = vault.info(pointer.id());
            helper.assertTrue(entry != null && entry.live() && Network.engine(helper).hasDevicePassword(node),
                    "the placed router was touched: " + entry);
        } finally {
            owner.leave();
        }
        Network.clear(helper, DEVICE);
        helper.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void factoryResetNeedsTheUnlock(GameTestHelper helper) {
        var owner = Players.join(helper, "clear-lua", new BlockPos(2, 2, 4));
        try {
            Devices.place(helper, DEVICE, ModContent.ROUTER, owner);
            var node = Network.pos(helper, DEVICE);
            var engine = Network.engine(helper);
            engine.setDevicePassword(node, "lua".getBytes(StandardCharsets.UTF_8));
            var peripheral = ((DeviceBlockEntity) helper.getLevel().getBlockEntity(helper.absolutePos(DEVICE)))
                    .peripheral();
            var computer = computer(6001);
            var refused = reset(peripheral, computer);
            helper.assertTrue(refused[0] == null && "denied".equals(refused[1]), "locked: " + refused[1]);
            helper.assertTrue(engine.unlockDevice(6001, node, "lua".getBytes(StandardCharsets.UTF_8)), "unlock");
            var done = reset(peripheral, computer);
            helper.assertTrue(Boolean.TRUE.equals(done[0]), "reset: " + done[0] + " " + (done.length > 1 ? done[1] : ""));
            helper.assertTrue(!engine.hasDevicePassword(node), "the password stayed");
        } finally {
            owner.leave();
        }
        Network.clear(helper, DEVICE);
        helper.succeed();
    }

    /** The item of a configured router which was just broken. */
    private static ItemStack broken(GameTestHelper helper, ServerPlayer owner) {
        Devices.place(helper, DEVICE, ModContent.ROUTER, owner);
        Network.engine(helper).setDevicePassword(Network.pos(helper, DEVICE),
                "mine".getBytes(StandardCharsets.UTF_8));
        var at = helper.absolutePos(DEVICE);
        helper.getLevel().destroyBlock(at, true);
        var drops = helper.getLevel().getEntitiesOfClass(ItemEntity.class, new AABB(at).inflate(2),
                entity -> entity.getItem().has(DevicePointer.TYPE));
        helper.assertTrue(drops.size() == 1, "one configured item: " + drops);
        var stack = drops.getFirst().getItem().copy();
        drops.getFirst().discard();
        return stack;
    }

    /** Puts the item into a crafting table and shift-clicks the result, as a player would. */
    private static void craft(GameTestHelper helper, ServerPlayer player, ItemStack stack) {
        var menu = new CraftingMenu(1, player.getInventory(),
                ContainerLevelAccess.create(helper.getLevel(), helper.absolutePos(TABLE)));
        menu.getSlot(1).set(stack.copy());
        helper.assertTrue(!menu.getSlot(0).getItem().isEmpty()
                && !menu.getSlot(0).getItem().has(DevicePointer.TYPE), "no blank result");
        menu.clicked(0, 0, ClickType.QUICK_MOVE, player);
        helper.assertTrue(menu.getSlot(1).getItem().isEmpty(), "the ingredient stayed");
    }

    private static ItemStack device(boolean contents) {
        return DeviceVault.stack(ModContent.ROUTER, new DevicePointer(UUID.randomUUID(), 1, "", contents));
    }

    private static CraftingInput input(List<ItemStack> stacks) {
        return CraftingInput.of(stacks.size(), 1, stacks);
    }

    private static CraftingRecipe recipe(GameTestHelper helper, List<ItemStack> stacks) {
        return helper.getLevel().getRecipeManager()
                .getRecipeFor(RecipeType.CRAFTING, input(stacks), helper.getLevel())
                .map(holder -> holder.value()).orElse(null);
    }

    private static Object[] reset(IPeripheral peripheral, IComputerAccess computer) {
        try {
            for (var method : peripheral.getClass().getMethods()) {
                if (method.getName().equals("factoryReset")) {
                    method.setAccessible(true); // the class itself is not public
                    return (Object[]) method.invoke(peripheral, computer);
                }
            }
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
        throw new AssertionError("no factoryReset");
    }

    private static IComputerAccess computer(int id) {
        return (IComputerAccess) Proxy.newProxyInstance(ClearingGameTests.class.getClassLoader(),
                new Class<?>[] { IComputerAccess.class }, (proxy, method, args) -> {
                    if (method.getName().equals("getID")) return id;
                    throw new UnsupportedOperationException(method.getName());
                });
    }
}
