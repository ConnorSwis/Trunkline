package dev.trunkline.mod.fax;

import dev.trunkline.mod.ModContent;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.NonNullList;
import net.minecraft.world.item.DyeItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.CraftingBookCategory;
import net.minecraft.world.item.crafting.CraftingInput;
import net.minecraft.world.item.crafting.CustomRecipe;
import net.minecraft.world.item.crafting.RecipeSerializer;
import net.minecraft.world.item.crafting.SimpleCraftingRecipeSerializer;
import net.minecraft.world.level.Level;

/** Copies a fax page by hand, like a book: the page stays, paper and a dye become the copy. */
public final class FaxCopyRecipe extends CustomRecipe {
    public static final RecipeSerializer<FaxCopyRecipe> SERIALIZER =
            new SimpleCraftingRecipeSerializer<>(FaxCopyRecipe::new);

    private FaxCopyRecipe(CraftingBookCategory category) {
        super(category);
    }

    /** The one written page in a grid holding it, one paper and one dye; otherwise empty. */
    private static ItemStack page(CraftingInput input) {
        var page = ItemStack.EMPTY;
        int paper = 0, dye = 0, other = 0;
        for (var stack : input.items()) {
            if (stack.isEmpty()) continue;
            if (stack.has(FaxPageItem.CONTENT) && page.isEmpty()) page = stack;
            else if (stack.is(Items.PAPER)) paper++;
            else if (stack.getItem() instanceof DyeItem) dye++;
            else other++;
        }
        return paper == 1 && dye == 1 && other == 0 ? page : ItemStack.EMPTY;
    }

    @Override
    public boolean matches(CraftingInput input, Level level) {
        return !page(input).isEmpty();
    }

    @Override
    public ItemStack assemble(CraftingInput input, HolderLookup.Provider registries) {
        var page = page(input);
        return page.isEmpty() ? ItemStack.EMPTY : page.copyWithCount(1);
    }

    @Override
    public NonNullList<ItemStack> getRemainingItems(CraftingInput input) {
        var left = NonNullList.withSize(input.size(), ItemStack.EMPTY);
        for (int i = 0; i < input.size(); i++) {
            if (input.getItem(i).has(FaxPageItem.CONTENT)) left.set(i, input.getItem(i).copyWithCount(1));
        }
        return left;
    }

    @Override
    public ItemStack getResultItem(HolderLookup.Provider registries) {
        return new ItemStack(ModContent.FAX_PAGE);
    }

    @Override
    public boolean canCraftInDimensions(int width, int height) {
        return width * height >= 3;
    }

    @Override
    public RecipeSerializer<?> getSerializer() {
        return SERIALIZER;
    }
}
