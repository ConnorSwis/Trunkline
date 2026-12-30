package dev.trunkline.client.ui;

import io.wispforest.owo.ui.base.BaseComponent;
import io.wispforest.owo.ui.core.OwoUIDrawContext;
import io.wispforest.owo.ui.core.Sizing;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.locale.Language;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.FormattedText;
import net.minecraft.util.FormattedCharSequence;

/**
 * Text which never leaves its box: either one line cut off with an ellipsis (the whole of it then shows as a
 * tooltip), or wrapped onto as many lines as it needs.
 */
public final class Txt extends BaseComponent {
    private Component text;
    private final int colour;
    private final boolean wrap;
    private boolean centred;
    private int most = Integer.MAX_VALUE;
    /** A wrapped text split for {@link #splitFor}: kept, because it is asked for on every frame. */
    private List<FormattedCharSequence> split;
    private Component splitText;
    private int splitFor;
    private boolean ownTip;

    private Txt(Component text, int colour, boolean wrap) {
        this.text = text;
        this.colour = colour;
        this.wrap = wrap;
    }

    /** One line, as wide as the space allows. */
    public static Txt line(Component text, int colour) {
        return new Txt(text, colour, false);
    }

    /** Wrapped over the width it is given. */
    public static Txt wrapped(Component text, int colour) {
        var out = new Txt(text, colour, true);
        out.horizontalSizing(Sizing.fill(100));
        return out;
    }

    public Txt centred() {
        this.centred = true;
        return this;
    }

    /** No more lines than this; what is left out reads in the tooltip. */
    public Txt atMost(int lines) {
        this.most = lines;
        return this;
    }

    public Component text() {
        return text;
    }

    public Txt text(Component text) {
        if (!this.text.equals(text)) {
            this.text = text;
            // The tip which showed the whole of a cut line is of the old text.
            if (ownTip) tooltip(java.util.List.<net.minecraft.client.gui.screens.inventory.tooltip.ClientTooltipComponent>of());
            ownTip = false;
            notifyParentIfMounted();
        }
        return this;
    }

    private static net.minecraft.client.gui.Font font() {
        return Minecraft.getInstance().font;
    }

    private List<FormattedCharSequence> lines() {
        if (split == null || splitText != text || splitFor != width) {
            splitText = text;
            splitFor = width;
            split = font().split(text, Math.max(1, width));
        }
        return split;
    }

    @Override
    protected int determineHorizontalContentSize(Sizing sizing) {
        return Math.min(font().width(text), Math.max(0, space.width()));
    }

    @Override
    protected int determineVerticalContentSize(Sizing sizing) {
        return wrap ? Math.clamp(lines().size(), 1, most) * 10 - 1 : 9;
    }

    @Override
    public void draw(OwoUIDrawContext context, int mouseX, int mouseY, float partialTicks, float delta) {
        var font = font();
        if (wrap) {
            var all = lines();
            // All the lines in one draw call.
            context.drawManaged(() -> {
                int at = y;
                for (int i = 0; i < Math.min(most, all.size()); i++) {
                    var line = all.get(i);
                    if (i == most - 1 && all.size() > most) {
                        var dots = FormattedCharSequence.forward("...", net.minecraft.network.chat.Style.EMPTY);
                        line = FormattedCharSequence.composite(line, dots);
                    }
                    context.drawString(font, line, centred ? x + (width - font.width(line)) / 2 : x, at, colour,
                            false);
                    at += 10;
                }
            });
            return;
        }
        FormattedText shown = text;
        if (font.width(text) > width) {
            shown = FormattedText.composite(font.substrByWidth(text, Math.max(0, width - font.width("..."))),
                    FormattedText.of("..."));
        }
        context.drawString(font, Language.getInstance().getVisualOrder(shown),
                centred ? x + Math.max(0, (width - font.width(shown)) / 2) : x, y, colour, false);
    }

    @Override
    public void mount(io.wispforest.owo.ui.core.ParentComponent parent, int x, int y) {
        // A new layout or new resources: split anew.
        split = null;
        super.mount(parent, x, y);
        if (tooltip.isEmpty() && (wrap ? lines().size() > most : font().width(text) > width)) {
            tooltip(text);
            ownTip = true;
        }
    }
}
