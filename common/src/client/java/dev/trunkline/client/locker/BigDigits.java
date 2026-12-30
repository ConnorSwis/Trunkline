package dev.trunkline.client.locker;

import dev.trunkline.client.ui.Theme;
import io.wispforest.owo.ui.base.BaseComponent;
import io.wispforest.owo.ui.core.OwoUIDrawContext;
import io.wispforest.owo.ui.core.Sizing;
import net.minecraft.client.Minecraft;

/** A code in large digits. */
final class BigDigits extends BaseComponent {
    private final int wide;
    private final int scale;
    private String text;

    BigDigits(String text, int wide, int scale) {
        this.text = text;
        this.wide = wide;
        this.scale = scale;
    }

    void text(String next) {
        text = next;
    }

    @Override
    protected int determineHorizontalContentSize(Sizing sizing) {
        return wide;
    }

    @Override
    protected int determineVerticalContentSize(Sizing sizing) {
        return 8 * scale + 4;
    }

    @Override
    public void draw(OwoUIDrawContext context, int mouseX, int mouseY, float partialTicks, float delta) {
        var font = Minecraft.getInstance().font;
        var pose = context.pose();
        pose.pushPose();
        pose.translate(x + width / 2f, y + 2, 0);
        pose.scale(scale, scale, 1);
        context.drawString(font, text, -font.width(text) / 2, 0, Theme.TEXT, false);
        pose.popPose();
    }
}
