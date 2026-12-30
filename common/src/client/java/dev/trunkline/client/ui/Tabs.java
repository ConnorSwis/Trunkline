package dev.trunkline.client.ui;

import io.wispforest.owo.ui.core.OwoUIDrawContext;
import io.wispforest.owo.ui.core.Sizing;
import java.util.List;
import java.util.function.IntConsumer;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;

/** Views of one page, side by side with a line under the open one. Left and right choose with the keyboard. */
public final class Tabs extends Widget {
    private final List<Component> names;
    private final int index;
    private final int accent;
    private final IntConsumer changed;

    public Tabs(List<Component> names, int index, int accent, IntConsumer changed) {
        this.names = names;
        this.index = index;
        this.accent = accent;
        this.changed = changed;
        sizing(Sizing.fill(100), Sizing.fixed(16));
    }

    private void choose(int next) {
        if (next != index && next >= 0 && next < names.size()) changed.accept(next);
    }

    @Override
    protected Component narrationValue() {
        return names.get(index);
    }

    @Override
    protected void press(double x, double y) {
        choose((int) (x * names.size() / Math.max(1, width)));
    }

    @Override
    public boolean onKeyPress(int key, int scan, int modifiers) {
        if (key == GLFW.GLFW_KEY_LEFT || key == GLFW.GLFW_KEY_RIGHT) {
            choose(index + (key == GLFW.GLFW_KEY_LEFT ? -1 : 1));
            return true;
        }
        if (key == GLFW.GLFW_KEY_SPACE) {
            Theme.click();
            choose((index + 1) % names.size());
            return true;
        }
        if (key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER) return false;
        return super.onKeyPress(key, scan, modifiers);
    }

    @Override
    public void draw(OwoUIDrawContext context, int mouseX, int mouseY, float partialTicks, float delta) {
        var font = Minecraft.getInstance().font;
        context.fill(x, y + height - 1, x + width, y + height, Theme.BORDER);
        for (int i = 0; i < names.size(); i++) {
            int left = x + i * width / names.size(), right = x + (i + 1) * width / names.size();
            boolean over = isHovered() && mouseX >= left && mouseX < right;
            if (i == index) Theme.rounded(context, left, y, right - left, height - 1, Theme.CARD);
            else if (over) Theme.rounded(context, left, y, right - left, height - 1, 0xFF1B2230);
            var text = net.minecraft.locale.Language.getInstance()
                    .getVisualOrder(font.substrByWidth(names.get(i), right - left - 4));
            context.drawString(font, text, left + (right - left - font.width(text)) / 2, y + 4,
                    i == index ? Theme.TEXT : Theme.MUTED, false);
            if (i == index) context.fill(left + 2, y + height - 2, right - 2, y + height, accent);
        }
    }
}
