package dev.trunkline.client.ui;

import io.wispforest.owo.ui.container.Containers;
import io.wispforest.owo.ui.container.FlowLayout;
import io.wispforest.owo.ui.core.HorizontalAlignment;
import io.wispforest.owo.ui.core.Insets;
import io.wispforest.owo.ui.core.Sizing;
import io.wispforest.owo.ui.core.VerticalAlignment;
import java.util.List;
import net.minecraft.network.chat.Component;

/** The building blocks pages are made of: rows, cards, problem cards, empty states, labelled values. */
public final class Ui {
    private Ui() {
    }

    /**
     * A flow which is never less than nothing high: the library takes a gap off an empty one, which moves what
     * follows up over what is above and gives a scrolling page more room than there is.
     */
    private static final class Column extends FlowLayout {
        Column(Sizing horizontal, Sizing vertical) {
            super(horizontal, vertical, FlowLayout.Algorithm.VERTICAL);
        }

        @Override
        protected int determineVerticalContentSize(Sizing sizing) {
            return Math.max(0, super.determineVerticalContentSize(sizing));
        }
    }

    public static FlowLayout column() {
        var out = new Column(Sizing.fill(100), Sizing.content());
        out.gap(Theme.GAP);
        return out;
    }

    public static FlowLayout row() {
        var out = Containers.horizontalFlow(Sizing.fill(100), Sizing.content());
        out.gap(Theme.GAP);
        out.verticalAlignment(VerticalAlignment.CENTER);
        return out;
    }

    /** A horizontal group only as wide as what is in it. */
    public static FlowLayout group() {
        var out = Containers.horizontalFlow(Sizing.content(), Sizing.content());
        out.gap(2);
        out.verticalAlignment(VerticalAlignment.CENTER);
        return out;
    }

    public static FlowLayout card() {
        var out = column();
        out.gap(2);
        out.padding(Insets.of(5));
        out.surface(Theme.card(Theme.CARD));
        return out;
    }

    /** Takes the room left over in a row. */
    public static FlowLayout stretch() {
        var out = new Column(Sizing.expand(), Sizing.content());
        out.gap(1);
        return out;
    }

    public static Btn button(String id, Component label, Icon icon, Btn.Style style, int accent, Runnable action) {
        var out = new Btn(label, icon, style, accent, action);
        out.id(id);
        return out;
    }

    public static Btn iconButton(String id, Icon icon, Component tooltip, Runnable action) {
        var out = new Btn(null, icon, Btn.Style.GHOST, 0, action);
        out.id(id);
        out.tooltip(tooltip);
        return out;
    }

    /**
     * One entry of a list: icon, name and summary, state words and the buttons. Hovering lights it up.
     */
    public static FlowLayout listRow(Icon icon, int iconColour, Component name, Component summary, int summaryColour,
            List<? extends io.wispforest.owo.ui.core.Component> actions) {
        var out = Containers.horizontalFlow(Sizing.fill(100), Sizing.fixed(26));
        out.gap(Theme.GAP);
        out.padding(Insets.of(0, 0, 4, 2));
        out.verticalAlignment(VerticalAlignment.CENTER);
        out.surface((context, c) -> Theme.raised(context, c.x(), c.y(), c.width(), c.height(),
                c.isInBoundingBox(mouseX(), mouseY()) ? Theme.CARD_HOVER : Theme.CARD));
        if (icon != null) out.child(new IconView(icon, iconColour));
        var text = stretch();
        text.child(Txt.line(name, Theme.TEXT).horizontalSizing(Sizing.fill(100)));
        if (summary != null) text.child(Txt.line(summary, summaryColour).horizontalSizing(Sizing.fill(100)));
        out.child(text);
        var buttons = group();
        buttons.gap(0);
        for (var action : actions) buttons.child(action);
        out.child(buttons);
        return out;
    }

    private static double mouseX() {
        var mc = net.minecraft.client.Minecraft.getInstance();
        return mc.mouseHandler.xpos() * mc.getWindow().getGuiScaledWidth() / mc.getWindow().getScreenWidth();
    }

    private static double mouseY() {
        var mc = net.minecraft.client.Minecraft.getInstance();
        return mc.mouseHandler.ypos() * mc.getWindow().getGuiScaledHeight() / mc.getWindow().getScreenHeight();
    }

    /** What is wrong, in one sentence, with the button that fixes it or shows how. */
    public static FlowLayout problemCard(Component text, Btn fix) {
        var out = row();
        out.padding(Insets.of(5));
        out.surface(Theme.framed(0xFF332A14, Theme.shade(Theme.WARN, 0.75f)));
        out.child(new IconView(Icon.WARN, Theme.WARN));
        var words = stretch();
        words.child(Txt.wrapped(text, Theme.TEXT));
        out.child(words);
        out.child(fix);
        return out;
    }

    /** A note which needs attention but has nothing to press. */
    public static FlowLayout note(Icon icon, Component text, int colour) {
        var out = row();
        out.padding(Insets.of(5));
        out.surface(Theme.card(Theme.CARD));
        out.child(new IconView(icon, colour));
        var words = stretch();
        words.child(Txt.wrapped(text, Theme.MUTED));
        out.child(words);
        return out;
    }

    /** Something which would be nice to set up, without alarm, with a button which shows how. */
    public static FlowLayout hint(Icon icon, Component text, Btn show) {
        var out = note(icon, text, Theme.MUTED);
        out.child(show);
        return out;
    }

    /** A list with nothing in it says what it is for and offers to add the first entry. */
    public static FlowLayout emptyState(Icon icon, Component title, Component help, Btn add) {
        var out = column();
        out.horizontalAlignment(HorizontalAlignment.CENTER);
        out.padding(Insets.of(8));
        out.surface((context, c) -> Theme.sunken(context, c.x(), c.y(), c.width(), c.height()));
        out.child(new IconView(icon, Theme.MUTED, 0xFF222A38));
        out.child(Txt.wrapped(title, Theme.TEXT).centred());
        out.child(Txt.wrapped(help, Theme.MUTED).centred());
        if (add != null) out.child(add);
        return out;
    }

    /** A name on the left, its value on the right. */
    public static FlowLayout fact(Component name, Component value) {
        return fact(name, Txt.line(value, Theme.TEXT));
    }

    /** The same with a value which the caller keeps, to change it in place. */
    public static FlowLayout fact(Component name, Txt value) {
        var out = row();
        int wide = Math.max(95, net.minecraft.client.Minecraft.getInstance().font.width(name));
        out.child(Txt.line(name, Theme.MUTED).horizontalSizing(Sizing.fixed(wide)));
        var rest = stretch();
        rest.child(value.horizontalSizing(Sizing.fill(100)));
        out.child(rest);
        return out;
    }

    public static Txt heading(Component text) {
        var out = Txt.line(text, Theme.MUTED);
        out.margins(Insets.top(2));
        return out;
    }
}
