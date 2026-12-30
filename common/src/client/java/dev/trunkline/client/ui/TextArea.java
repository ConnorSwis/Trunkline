package dev.trunkline.client.ui;

import io.wispforest.owo.ui.component.TextAreaComponent;
import io.wispforest.owo.ui.core.OwoUIDrawContext;
import io.wispforest.owo.ui.core.Sizing;
import io.wispforest.owo.ui.util.ScissorStack;
import net.minecraft.client.gui.GuiGraphics;

/** A box for several lines, framed like {@link TextInput} instead of the game's plain black. */
public final class TextArea extends TextAreaComponent {
    public TextArea(Sizing horizontalSizing, Sizing verticalSizing) {
        super(horizontalSizing, verticalSizing);
    }

    @Override
    protected void renderBackground(GuiGraphics graphics) {
        Theme.framed(OwoUIDrawContext.of(graphics), getX(), getY(), getWidth(), getHeight(), Theme.FIELD,
                isFocused() ? Theme.TEXT : Theme.BORDER);
    }

    /**
     * As the game draws it, but cut to the box as it lies on screen. The game's own cut ignores the scale the
     * phone is drawn with, so the text was clipped to some other rectangle and only the empty box was left. The
     * game's also drops the cut of the page around it; this one stays inside it.
     */
    @Override
    public void renderWidget(GuiGraphics graphics, int mouseX, int mouseY, float delta) {
        if (!visible) return;
        renderBackground(graphics);
        var pose = graphics.pose();
        graphics.flush();
        ScissorStack.push(getX() + 1, getY() + 1, getWidth() - 2, getHeight() - 2, pose);
        pose.pushPose();
        pose.translate(0, -scrollAmount(), 0);
        renderContents(graphics, mouseX, mouseY, delta);
        pose.popPose();
        graphics.flush();
        ScissorStack.pop();
        renderDecorations(graphics);
    }
}
