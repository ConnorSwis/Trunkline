package dev.trunkline.client.ui;

import io.wispforest.owo.ui.core.OwoUIDrawContext;
import io.wispforest.owo.ui.core.Sizing;
import java.util.function.BiConsumer;
import org.lwjgl.glfw.GLFW;

/**
 * A slider with one handle, or two for a range. Drag or click moves the nearer handle; left and right move it by
 * one (shift: ten), and space picks the other handle.
 */
public final class Slider extends Widget {
    private final int min;
    private final int max;
    private final boolean range;
    private int low;
    private int high;
    private int active;
    private final int accent;
    private final BiConsumer<Integer, Integer> changed;

    private Slider(int min, int max, int low, int high, boolean range, int accent,
            BiConsumer<Integer, Integer> changed) {
        this.min = min;
        this.max = Math.max(max, min + 1);
        this.low = Math.clamp(low, this.min, this.max);
        this.high = Math.clamp(high, this.low, this.max);
        this.range = range;
        this.accent = accent;
        this.changed = changed;
        horizontalSizing(Sizing.fill(100));
    }

    public static Slider single(int min, int max, int value, int accent, java.util.function.IntConsumer changed) {
        return new Slider(min, max, value, value, false, accent, (a, b) -> changed.accept(a));
    }

    public static Slider range(int min, int max, int low, int high, int accent, BiConsumer<Integer, Integer> changed) {
        return new Slider(min, max, low, high, true, accent, changed);
    }

    private int at(int value) {
        return x + 3 + (int) ((long) (value - min) * (width - 6) / (max - min));
    }

    private void set(int value) {
        value = Math.clamp(value, min, max);
        int oldLow = low, oldHigh = high;
        if (!range) low = high = value;
        else if (active == 0) low = Math.min(value, high);
        else high = Math.max(value, low);
        if (low != oldLow || high != oldHigh) changed.accept(low, high);
    }

    private int valueAt(double localX) {
        return min + (int) Math.round((localX - 3) * (max - min) / Math.max(1, width - 6));
    }

    @Override
    protected net.minecraft.network.chat.Component narrationValue() {
        return net.minecraft.network.chat.Component.literal(range ? low + " - " + high : String.valueOf(high));
    }

    @Override
    protected void press(double px, double py) {
    }

    @Override
    public boolean onMouseDown(double mouseX, double mouseY, int button) {
        if (button != 0 || !enabled) return true;
        int value = valueAt(mouseX);
        if (range) active = Math.abs(value - low) < Math.abs(value - high) || value < low ? 0 : 1;
        set(value);
        return true;
    }

    @Override
    public boolean onMouseDrag(double mouseX, double mouseY, double deltaX, double deltaY, int button) {
        if (button == 0 && enabled) set(valueAt(mouseX));
        return true;
    }

    @Override
    public boolean onKeyPress(int key, int scan, int modifiers) {
        if (key == GLFW.GLFW_KEY_SPACE && range) {
            active ^= 1;
            return true;
        }
        if (key == GLFW.GLFW_KEY_LEFT || key == GLFW.GLFW_KEY_RIGHT) {
            int by = (modifiers & GLFW.GLFW_MOD_SHIFT) != 0 ? 10 : 1;
            set((active == 0 ? low : high) + (key == GLFW.GLFW_KEY_LEFT ? -by : by));
            return true;
        }
        return false;
    }

    @Override
    public void draw(OwoUIDrawContext context, int mouseX, int mouseY, float partialTicks, float delta) {
        context.fill(x + 3, y + 7, x + width - 3, y + 9, 0xFF3A4356);
        context.fill(range ? at(low) : x + 3, y + 7, at(high), y + 9, accent);
        Theme.rounded(context, at(low) - 3, y + 2, 7, 12, isFocused() && active == 0 ? 0xFFFFFFFF : 0xFFD3DAE8);
        if (range) Theme.rounded(context, at(high) - 3, y + 2, 7, 12, isFocused() && active == 1 ? 0xFFFFFFFF : 0xFFD3DAE8);
    }
}
