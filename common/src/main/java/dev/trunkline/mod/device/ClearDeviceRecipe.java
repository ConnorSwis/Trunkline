package dev.trunkline.mod.device;

import dev.trunkline.mod.ModContent;
import dev.trunkline.mod.net.NetworkService;
import java.util.UUID;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.NonNullList;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.CraftingBookCategory;
import net.minecraft.world.item.crafting.CraftingInput;
import net.minecraft.world.item.crafting.CustomRecipe;
import net.minecraft.world.item.crafting.RecipeSerializer;
import net.minecraft.world.item.crafting.SimpleCraftingRecipeSerializer;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;

/**
 * A configured device alone in a crafting grid gives the blank item; not while things are inside. The hardware
 * upgrade it had stays behind in the grid.
 *
 * <p>The record is cleared when the craft really happens, not while the result is only shown: that is when the game,
 * and a mod's crafter which does as the game does, asks for {@link #getRemainingItems}. Who crafted is what
 * {@code ResultSlotMixin} noted while a player took the result; a crafter block or another mod's machine leaves it
 * empty, and the record is then kept for an operator. A mod which crafts without asking leaves the record waiting as
 * it was; nothing is lost by that.
 */
public final class ClearDeviceRecipe extends CustomRecipe {
    public static final RecipeSerializer<ClearDeviceRecipe> SERIALIZER =
            new SimpleCraftingRecipeSerializer<>(ClearDeviceRecipe::new);

    /** The player whose taking of a crafting result is under way on this thread. */
    private static final ThreadLocal<UUID> CRAFTER = new ThreadLocal<>();

    private ClearDeviceRecipe(CraftingBookCategory category) {
        super(category);
    }

    /** From the result slot: the player who is taking a result, or null when done. */
    public static void crafting(UUID player) {
        if (player == null) CRAFTER.remove();
        else CRAFTER.set(player);
    }

    @Override
    public boolean matches(CraftingInput input, Level level) {
        return !device(input).isEmpty();
    }

    @Override
    public ItemStack assemble(CraftingInput input, HolderLookup.Provider registries) {
        var used = device(input);
        return used.isEmpty() ? ItemStack.EMPTY : new ItemStack(used.getItem());
    }

    @Override
    public NonNullList<ItemStack> getRemainingItems(CraftingInput input) {
        var used = device(input);
        var out = NonNullList.withSize(input.size(), ItemStack.EMPTY);
        if (crafted(used)) {
            var upgrade = upgrade(used);
            for (int slot = 0; slot < input.size(); slot++) {
                if (input.getItem(slot) == used) out.set(slot, upgrade);
            }
        }
        return out;
    }

    /** The item which raised the device to its tier, or nothing. */
    private static ItemStack upgrade(ItemStack used) {
        var pointer = used.get(DevicePointer.TYPE);
        var item = switch (pointer == null ? "" : pointer.tier()) {
            case "advanced" -> ModContent.ROUTER_UPGRADE_ADVANCED;
            case "enterprise" -> ModContent.ROUTER_UPGRADE_ENTERPRISE;
            case "carrier" -> ModContent.ROUTER_UPGRADE_CARRIER;
            default -> null;
        };
        return item == null ? ItemStack.EMPTY : new ItemStack(item);
    }

    @Override
    public boolean canCraftInDimensions(int width, int height) {
        return width * height >= 1;
    }

    @Override
    public RecipeSerializer<?> getSerializer() {
        return SERIALIZER;
    }

    /** The only thing in the grid, if it is a device with nothing inside; else empty. */
    private static ItemStack device(CraftingInput input) {
        var found = ItemStack.EMPTY;
        for (int slot = 0; slot < input.size(); slot++) {
            var stack = input.getItem(slot);
            if (stack.isEmpty()) continue;
            if (!found.isEmpty()) return ItemStack.EMPTY;
            found = stack;
        }
        var pointer = found.get(DevicePointer.TYPE);
        return pointer == null || pointer.contents() ? ItemStack.EMPTY : found;
    }

    /** Clears the record; false for a craft which is only shown, on a client, or of a stale or copied item. */
    private static boolean crafted(ItemStack used) {
        var pointer = used.get(DevicePointer.TYPE);
        var service = NetworkService.current();
        // A client asks too; only the server's own thread has a vault.
        if (pointer == null || service == null || !service.server().isSameThread()) return false;
        var vault = DeviceVault.get(service.server());
        var entry = vault.info(pointer.id());
        // A stale or copied item gives a blank device, and must not clear the one it was copied from.
        if (entry == null || entry.live() || entry.cleared() || entry.contents() || entry.gen() != pointer.gen()
                || !entry.kind().equals(BuiltInRegistries.BLOCK.getKey(Block.byItem(used.getItem())).toString())) {
            return false;
        }
        return vault.clear(pointer.id(), CRAFTER.get());
    }
}
