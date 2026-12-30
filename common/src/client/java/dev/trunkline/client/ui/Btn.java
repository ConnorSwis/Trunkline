package dev.trunkline.client.ui;

import io.wispforest.owo.ui.core.OwoUIDrawContext;
import io.wispforest.owo.ui.core.Sizing;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;

/** A button with an icon, a label, or both. Icon-only buttons must be given a tooltip. */
public final class Btn extends Widget {
    public enum Style {
        PRIMARY, NORMAL, DANGER, GHOST, NAV
    }

    private Component label;
    private final Icon icon;
    private final Style style;
    private final int accent;
    private final Runnable action;
    private boolean selected;
    private boolean alignLeft;
    private int padding = 8;

    public Btn(Component label, Icon icon, Style style, int accent, Runnable action) {
        this.label = label;
        this.icon = icon;
        this.style = style;
        this.accent = accent;
        this.action = action;
    }

    /** Shows as the current choice. */
    public Btn selected(boolean selected) {
        this.selected = selected;
        return this;
    }

    public Btn alignLeft() {
        this.alignLeft = true;
        return this;
    }

    /** Less room beside the label, for a row of choices which would otherwise break its words. */
    public Btn tight() {
        padding = 4;
        return this;
    }

    public Component label() {
        return label;
    }

    public Btn label(Component label) {
        this.label = label;
        notifyParentIfMounted();
        return this;
    }

    @Override
    protected Component narrationName() {
        return label;
    }

    @Override
    protected Component narrationValue() {
        return selected ? Component.translatable("gui.trunkline.narration.selected") : null;
    }

    @Override
    protected void press(double x, double y) {
        action.run();
    }

    @Override
    protected int determineHorizontalContentSize(Sizing sizing) {
        if (label == null) return 16;
        int natural = Minecraft.getInstance().font.width(label) + 12 + (icon == null ? 0 : Icon.SIZE + 3);
        return Math.min(natural, Math.max(16, space.width()));
    }

    private int room() {
        return Math.max(1, width - padding - (icon == null ? 0 : Icon.SIZE + 3));
    }

    private java.util.List<net.minecraft.util.FormattedCharSequence> lines() {
        return Minecraft.getInstance().font.split(label, room());
    }

    private boolean wraps() {
        return label != null && Minecraft.getInstance().font.width(label) > room();
    }

    @Override
    protected int determineVerticalContentSize(Sizing sizing) {
        return wraps() ? 26 : 16;
    }

    @Override
    protected java.util.List<Component> cutTexts() {
        // Two lines are drawn; only a longer label needs its tip.
        return wraps() && lines().size() > 2 ? java.util.List.of(label) : java.util.List.of();
    }

    @Override
    public void draw(OwoUIDrawContext context, int mouseX, int mouseY, float partialTicks, float delta) {
        boolean hover = isHovered();
        int face = switch (style) {
            case PRIMARY -> Theme.shade(accent, hover ? 0.68f : 0.55f);
            case DANGER -> Theme.shade(Theme.BAD, hover ? 0.68f : 0.52f);
            case NORMAL -> hover ? 0xFF3A465C : 0xFF2F394B;
            case GHOST -> hover ? 0xFF3A465C : 0;
            case NAV -> selected ? Theme.CARD : hover ? 0xFF1B2230 : 0;
        };
        if (!enabled) face = style == Style.GHOST ? 0 : 0xFF232A35;
        if (face != 0) {
            if (enabled && (style == Style.PRIMARY || style == Style.NORMAL || style == Style.DANGER)) {
                Theme.raised(context, x, y, width, height, face);
            } else {
                Theme.rounded(context, x, y, width, height, face);
            }
        }
        if (selected && style == Style.NAV) context.fill(x, y + 2, x + 2, y + height - 2, accent);
        if (selected && style != Style.NAV) Theme.framed(context, x, y, width, height, Theme.shade(accent, 0.4f), accent);
        int ink = !enabled ? 0xFF5F6879 : style == Style.NAV && !selected && !hover ? Theme.MUTED : Theme.TEXT;
        var font = Minecraft.getInstance().font;
        java.util.List<net.minecraft.util.FormattedCharSequence> shown = java.util.List.of();
        if (label != null && !wraps()) {
            shown = java.util.List.of(label.getVisualOrderText());
        } else if (label != null) {
            var all = lines();
            var second = all.size() > 2 ? net.minecraft.util.FormattedCharSequence.composite(all.get(1),
                    net.minecraft.util.FormattedCharSequence.forward("...", net.minecraft.network.chat.Style.EMPTY))
                    : all.size() > 1 ? all.get(1) : null;
            // Room for the dots is taken from the second line by the button's own padding.
            shown = second == null ? java.util.List.of(all.getFirst()) : java.util.List.of(all.getFirst(), second);
        }
        int textWidth = Math.min(room(), shown.stream().mapToInt(font::width).max().orElse(0));
        int content = textWidth + (icon == null ? 0 : Icon.SIZE + (label == null ? 0 : 3));
        int at = alignLeft ? x + 6 : x + (width - content) / 2;
        if (icon != null) {
            icon.draw(context, at, y + (height - Icon.SIZE) / 2,
                    style == Style.NAV && selected ? accent : ink);
            at += Icon.SIZE + 3;
        }
        int line = y + (height - 10 * shown.size() + 2) / 2;
        for (var text : shown) {
            context.drawString(font, text, at, line, ink, false);
            line += 10;
        }
    }
}
