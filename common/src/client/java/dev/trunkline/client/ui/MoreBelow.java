package dev.trunkline.client.ui;

import io.wispforest.owo.ui.base.BaseComponent;
import io.wispforest.owo.ui.core.OwoUIDrawContext;
import io.wispforest.owo.ui.core.Sizing;
import net.minecraft.client.Minecraft;

/** Says under a scroll area that it goes on; empty once the end has been reached. */
final class MoreBelow extends BaseComponent {
    private final Scroll<?> area;

    MoreBelow(Scroll<?> area) {
        this.area = area;
        sizing(Sizing.fill(100), Sizing.fixed(9));
    }

    @Override
    public void draw(OwoUIDrawContext context, int mouseX, int mouseY, float partialTicks, float delta) {
        if (!area.moreBelow()) return;
        var font = Minecraft.getInstance().font;
        var words = Theme.t("more_below").copy().append(" \u25BE");
        context.drawString(font, words, x + (width - font.width(words)) / 2, y + 1, Theme.WARN, false);
    }
}
