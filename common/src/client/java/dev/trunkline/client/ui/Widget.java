package dev.trunkline.client.ui;

import io.wispforest.owo.ui.base.BaseComponent;
import io.wispforest.owo.ui.core.CursorStyle;
import io.wispforest.owo.ui.core.OwoUIDrawContext;
import io.wispforest.owo.ui.core.Sizing;
import org.lwjgl.glfw.GLFW;

/** A control: hover, keyboard focus with a visible ring, the vanilla click, Enter or Space to press. */
public abstract class Widget extends BaseComponent {
    protected boolean enabled = true;

    public boolean enabled() {
        return enabled;
    }

    public Widget enabled(boolean enabled) {
        this.enabled = enabled;
        cursorStyle(enabled ? CursorStyle.HAND : CursorStyle.NONE);
        return this;
    }

    protected Widget() {
        cursorStyle(CursorStyle.HAND);
    }

    /** What a click or Enter does; x and y are within the control, or its middle for the keyboard. */
    protected abstract void press(double x, double y);

    protected boolean isHovered() {
        return hovered && enabled;
    }

    protected boolean isFocused() {
        var handler = focusHandler();
        return handler != null && handler.focused() == this;
    }

    private static final int TIP_WIDTH = 200;

    /** A tip's text broken into lines which fit a window. */
    public static java.util.List<net.minecraft.client.gui.screens.inventory.tooltip.ClientTooltipComponent> tip(
            net.minecraft.network.chat.Component text) {
        return net.minecraft.client.Minecraft.getInstance().font.split(text, TIP_WIDTH).stream()
                .map(net.minecraft.client.gui.screens.inventory.tooltip.ClientTooltipComponent::create).toList();
    }

    /** The tip given from outside; the whole of a cut text goes in front of it. */
    private net.minecraft.network.chat.Component said;

    @Override
    public io.wispforest.owo.ui.core.Component tooltip(net.minecraft.network.chat.Component text) {
        said = text;
        return tooltip(tip(text));
    }

    /** The texts which do not fit at the present width, each as it would read in full. */
    protected java.util.List<net.minecraft.network.chat.Component> cutTexts() {
        return java.util.List.of();
    }

    @Override
    public void mount(io.wispforest.owo.ui.core.ParentComponent parent, int x, int y) {
        super.mount(parent, x, y);
        var cut = cutTexts();
        if (cut.isEmpty()) return;
        var lines = new java.util.ArrayList<net.minecraft.client.gui.screens.inventory.tooltip.ClientTooltipComponent>();
        for (var text : cut) lines.addAll(tip(text));
        if (said != null) lines.addAll(tip(said));
        tooltip(lines);
    }

    /** {@code text} if it is wider than {@code room}, for {@link #cutTexts()}. */
    protected static void ifCut(java.util.List<net.minecraft.network.chat.Component> into,
            net.minecraft.network.chat.Component text, int room) {
        if (text != null && net.minecraft.client.Minecraft.getInstance().font.width(text) > room) into.add(text);
    }

    // ---- the narrator ----

    /** What the control is called, when it has a word of its own for it. */
    protected net.minecraft.network.chat.Component narrationName() {
        return null;
    }

    /** What it is set to, for a control which has a setting. */
    protected net.minecraft.network.chat.Component narrationValue() {
        return null;
    }

    /**
     * What the narrator says of this control: its own name or else its tip, or else the words which stand beside
     * it (a switch in a row), and then its setting.
     */
    public final net.minecraft.network.chat.Component narration() {
        var words = new java.util.ArrayList<String>();
        var name = narrationName() != null ? narrationName() : said;
        if (name != null) words.add(name.getString());
        if (name == null && parent() != null && parent().parent() != null) {
            var around = new java.util.ArrayList<io.wispforest.owo.ui.core.Component>();
            parent().parent().collectDescendants(around);
            for (var each : around) {
                if (each instanceof Txt text) words.add(text.text().getString());
            }
        }
        if (narrationValue() != null) words.add(narrationValue().getString());
        return net.minecraft.network.chat.Component.literal(String.join(", ", words));
    }

    /** What was last said of the control, so that each change is said once. */
    private net.minecraft.network.chat.Component spoken;

    @Override
    public void onFocusLost() {
        super.onFocusLost();
        spoken = null;
    }

    @Override
    public boolean canFocus(FocusSource source) {
        return enabled;
    }

    @Override
    public boolean onMouseDown(double mouseX, double mouseY, int button) {
        super.onMouseDown(mouseX, mouseY, button);
        if (button != 0 || !enabled) return true;
        Theme.click();
        press(mouseX, mouseY);
        return true;
    }

    @Override
    public boolean onKeyPress(int key, int scan, int modifiers) {
        if (enabled && (key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER || key == GLFW.GLFW_KEY_SPACE)) {
            Theme.click();
            press(width / 2.0, height / 2.0);
            return true;
        }
        return super.onKeyPress(key, scan, modifiers);
    }

    @Override
    public void drawFocusHighlight(OwoUIDrawContext context, int mouseX, int mouseY, float partialTicks, float delta) {
        context.renderOutline(x - 1, y - 1, width + 2, height + 2, 0xFFFFFFFF);
        // The library draws this for keyboard focus only: the control is said when it gets it, and when it changes.
        var now = narration();
        if (!now.equals(spoken)) {
            spoken = now;
            net.minecraft.client.Minecraft.getInstance().getNarrator().sayNow(now);
        }
    }

    /** Controls have one natural height unless a sizing says otherwise. */
    @Override
    protected int determineVerticalContentSize(Sizing sizing) {
        return 16;
    }
}
