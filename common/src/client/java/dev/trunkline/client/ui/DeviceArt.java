package dev.trunkline.client.ui;

import io.wispforest.owo.ui.base.BaseComponent;
import io.wispforest.owo.ui.core.OwoUIDrawContext;
import io.wispforest.owo.ui.core.Sizing;
import java.util.function.Supplier;
import net.minecraft.world.item.ItemStack;

/** A block or item drawn large, as it looks in the game, on a sunken tile with a line of the device's colour. */
public final class DeviceArt extends BaseComponent {
    private final Supplier<ItemStack> stack;
    private final Icon fallback;
    private final int accent;
    private final int side;

    public DeviceArt(Supplier<ItemStack> stack, Icon fallback, int accent, int side) {
        this.stack = stack;
        this.fallback = fallback;
        this.accent = accent;
        this.side = side;
        sizing(Sizing.fixed(side), Sizing.fixed(side));
    }

    @Override
    public void draw(OwoUIDrawContext context, int mouseX, int mouseY, float partialTicks, float delta) {
        Theme.sunken(context, x, y, side, side);
        context.fill(x + 3, y + side - 2, x + side - 3, y + side - 1, accent);
        draw(context, stack.get(), fallback, accent, x + side / 2, y + side / 2, (side - 4) / 16f);
    }

    /** Draws {@code stack} centred on a point; the icon stands in for a block which has no item. */
    public static void draw(net.minecraft.client.gui.GuiGraphics g, ItemStack stack, Icon fallback, int colour,
            int centreX, int centreY, float scale) {
        if (stack == null || stack.isEmpty()) {
            if (fallback != null) fallback.draw(g, centreX - Icon.SIZE / 2, centreY - Icon.SIZE / 2, colour);
            return;
        }
        var pose = g.pose();
        pose.pushPose();
        // Kept low: the item must stay under dialogs and dropdowns, which lie from 100 up.
        pose.translate(centreX, centreY, -90);
        pose.scale(scale, scale, 1);
        g.renderItem(stack, -8, -8);
        pose.popPose();
    }
}
