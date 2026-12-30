package dev.trunkline.client.ui;

import io.wispforest.owo.ui.core.OwoUIDrawContext;
import io.wispforest.owo.ui.core.Sizing;
import java.util.function.IntConsumer;
import net.minecraft.client.Minecraft;
import org.lwjgl.glfw.GLFW;

/** A number with a minus and a plus button. Left/right and the mouse wheel step it too; shift steps by ten. */
public final class Stepper extends Widget {
    private int value;
    private final int min;
    private final int max;
    private final IntConsumer changed;

    public Stepper(int value, int min, int max, IntConsumer changed) {
        this.value = Math.clamp(value, min, max);
        this.min = min;
        this.max = max;
        this.changed = changed;
    }

    public int value() {
        return value;
    }

    private void step(int by) {
        if (net.minecraft.client.gui.screens.Screen.hasShiftDown()) by *= 10;
        int next = Math.clamp(value + by, min, max);
        if (next == value) return;
        value = next;
        changed.accept(value);
    }

    @Override
    protected net.minecraft.network.chat.Component narrationValue() {
        return net.minecraft.network.chat.Component.literal(String.valueOf(value));
    }

    @Override
    protected void press(double x, double y) {
        if (x < 16) step(-1);
        else if (x >= width - 16) step(1);
    }

    @Override
    public boolean onKeyPress(int key, int scan, int modifiers) {
        if (key == GLFW.GLFW_KEY_LEFT || key == GLFW.GLFW_KEY_RIGHT) {
            step(key == GLFW.GLFW_KEY_LEFT ? -1 : 1);
            return true;
        }
        return false;
    }

    @Override
    public boolean onMouseScroll(double mouseX, double mouseY, double amount) {
        step(amount > 0 ? 1 : -1);
        return true;
    }

    @Override
    protected int determineHorizontalContentSize(Sizing sizing) {
        return 72;
    }

    @Override
    public void draw(OwoUIDrawContext context, int mouseX, int mouseY, float partialTicks, float delta) {
        var font = Minecraft.getInstance().font;
        Theme.framed(context, x, y, width, height, Theme.FIELD, Theme.BORDER);
        for (int side = 0; side < 2; side++) {
            int left = side == 0 ? x : x + width - 16;
            boolean over = isHovered() && mouseX >= left && mouseX < left + 16;
            Theme.rounded(context, left + 1, y + 1, 14, height - 2, over ? 0xFF4A556A : 0xFF2F394B);
            context.drawCenteredString(font, side == 0 ? "-" : "+", left + 8, y + 4, Theme.TEXT);
        }
        context.drawCenteredString(font, String.valueOf(value), x + width / 2, y + 4, Theme.TEXT);
    }
}
