package dev.trunkline.client.ui;

import io.wispforest.owo.ui.core.OwoUIDrawContext;
import io.wispforest.owo.ui.core.Sizing;
import java.util.List;
import java.util.function.IntConsumer;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;

/** A few choices side by side, one of them taken. Left, right and Space choose with the keyboard. */
public final class Segmented extends Widget {
    private final List<Component> options;
    private int index;
    private final int accent;
    private final IntConsumer changed;

    public Segmented(List<Component> options, int index, int accent, IntConsumer changed) {
        this.options = options;
        this.index = index;
        this.accent = accent;
        this.changed = changed;
        horizontalSizing(Sizing.fill(100));
    }

    private void choose(int next) {
        if (next == index || next < 0 || next >= options.size()) return;
        index = next;
        changed.accept(next);
    }

    @Override
    protected Component narrationValue() {
        return index < 0 ? null : options.get(index);
    }

    @Override
    protected void press(double x, double y) {
        choose((int) (x * options.size() / Math.max(1, width)));
    }

    @Override
    public boolean onKeyPress(int key, int scan, int modifiers) {
        if (key == GLFW.GLFW_KEY_LEFT || key == GLFW.GLFW_KEY_RIGHT) {
            choose(index + (key == GLFW.GLFW_KEY_LEFT ? -1 : 1));
            return true;
        }
        if (key == GLFW.GLFW_KEY_SPACE) {
            Theme.click();
            choose(index < 0 ? 0 : (index + 1) % options.size());
            return true;
        }
        // Enter belongs to the dialog: the keyboard has no "middle" to press between two choices.
        if (key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER) return false;
        return super.onKeyPress(key, scan, modifiers);
    }

    @Override
    protected int determineHorizontalContentSize(Sizing sizing) {
        var font = Minecraft.getInstance().font;
        return options.stream().mapToInt(o -> font.width(o) + 14).max().orElse(20) * options.size();
    }

    @Override
    public void draw(OwoUIDrawContext context, int mouseX, int mouseY, float partialTicks, float delta) {
        var font = Minecraft.getInstance().font;
        Theme.framed(context, x, y, width, height, Theme.FIELD, Theme.BORDER);
        for (int i = 0; i < options.size(); i++) {
            int left = x + i * width / options.size(), right = x + (i + 1) * width / options.size();
            if (i == index) {
                Theme.rounded(context, left + 1, y + 1, right - left - 2, height - 2, Theme.shade(accent, 0.55f));
            } else if (isHovered() && mouseX >= left && mouseX < right) {
                Theme.rounded(context, left + 1, y + 1, right - left - 2, height - 2, Theme.CARD_HOVER);
            }
            var text = net.minecraft.locale.Language.getInstance()
                    .getVisualOrder(font.substrByWidth(options.get(i), right - left - 4));
            context.drawString(font, text, left + (right - left - font.width(text)) / 2, y + 4,
                    i == index ? Theme.TEXT : Theme.MUTED, false);
        }
    }
}
