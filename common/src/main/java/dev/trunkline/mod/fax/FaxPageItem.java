package dev.trunkline.mod.fax;

import dev.trunkline.mod.ModContent;
import java.util.List;
import net.minecraft.ChatFormatting;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;

/** A printed fax. Using it opens it to read (the client does that). */
public final class FaxPageItem extends Item {
    public static final DataComponentType<FaxPage> CONTENT = DataComponentType.<FaxPage>builder()
            .persistent(FaxPage.CODEC).networkSynchronized(FaxPage.STREAM_CODEC.cast()).build();

    public FaxPageItem(Properties properties) {
        super(properties);
    }

    public static ItemStack of(FaxPage page) {
        var stack = new ItemStack(ModContent.FAX_PAGE);
        stack.set(CONTENT, page);
        return stack;
    }

    @Override
    public void appendHoverText(ItemStack stack, TooltipContext context, List<Component> lines, TooltipFlag flag) {
        var page = stack.get(CONTENT);
        lines.add(Component.translatable("tooltip.trunkline.fax_page").withStyle(ChatFormatting.GRAY));
        // A written page also says who sent it.
        if (page == null) return;
        if (!page.title().isEmpty()) lines.add(Component.literal(page.title()).withStyle(ChatFormatting.WHITE));
        lines.add(Component.translatable("item.trunkline.fax_page.from", Component.literal(page.from()))
                .withStyle(ChatFormatting.GRAY));
        lines.add(Component.translatable("item.trunkline.fax_page.page", page.page(), page.pages())
                .withStyle(ChatFormatting.GRAY));
    }
}
