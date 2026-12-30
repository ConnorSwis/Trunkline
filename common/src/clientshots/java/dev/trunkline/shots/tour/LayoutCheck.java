package dev.trunkline.shots.tour;

import dev.trunkline.client.ui.Btn;
import dev.trunkline.client.ui.Icon;
import dev.trunkline.client.ui.Pill;
import dev.trunkline.client.ui.Theme;
import dev.trunkline.client.ui.Toggle;
import dev.trunkline.client.ui.Txt;
import dev.trunkline.client.ui.Widget;
import io.wispforest.owo.ui.base.BaseOwoHandledScreen;
import io.wispforest.owo.ui.base.BaseOwoScreen;
import io.wispforest.owo.ui.container.FlowLayout;
import io.wispforest.owo.ui.container.ScrollContainer;
import io.wispforest.owo.ui.core.Component;
import io.wispforest.owo.ui.core.OwoUIAdapter;
import io.wispforest.owo.ui.core.ParentComponent;
import io.wispforest.owo.ui.core.Positioning;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.FormattedText;

/**
 * Measures the component tree of the screen which is open and says what does not fit: a text or control past its
 * parent or the window, two neighbours on top of each other, something under a scroll bar or a toast, text which
 * is cut with no way to read the whole of it, an error which is out of view. Units are the screen's own.
 */
final class LayoutCheck {
    private final List<String> found = new ArrayList<>();
    private final int width;
    private final int height;
    private final Font font = Minecraft.getInstance().font;

    private LayoutCheck(int width, int height) {
        this.width = width;
        this.height = height;
    }

    static FlowLayout root(Screen screen) {
        if (!(screen instanceof BaseOwoScreen<?>) && !(screen instanceof BaseOwoHandledScreen<?, ?>)) return null;
        OwoUIAdapter<FlowLayout> adapter = Reflect.get(screen, "uiAdapter");
        return adapter == null ? null : adapter.rootComponent;
    }

    static List<String> check(Screen screen) {
        var root = root(screen);
        // The printed fax page draws itself; it is only looked at.
        if (root == null) return List.of();
        var check = new LayoutCheck(screen.width, screen.height);
        check.walk(root, null, null);
        check.keys(screen, root);
        check.toasts(screen, root);
        check.room(screen);
        return check.found;
    }

    /** A keypad is one thing: all twelve keys are on the page, or none. */
    private void keys(Screen screen, FlowLayout root) {
        // The cellphone scrolls, and its contact form has a box for a number with no keys by design.
        if (!Reflect.has(screen, "scroll") || screen.getClass().getSimpleName().equals("CellScreen")) return;
        long shown = java.util.stream.Stream.of("1", "2", "3", "4", "5", "6", "7", "8", "9", "*", "0", "#")
                .filter(k -> root.childById(Component.class, "key-" + k) != null).count();
        if (shown > 0 && shown < 12) found.add("only " + shown + " of the 12 keys are on the page");
        if (shown == 0 && root.childById(Component.class, "number-box") != null
                && !screen.getClass().getSimpleName().equals("FaxScreen")
                && root.childById(Component.class, "sheet-no") == null) {
            found.add("a number box without its keys");
        }
    }

    private void walk(Component component, ParentComponent parent, ScrollContainer<?> area) {
        if (parent != null) bounds(component, parent, area);
        content(component, area);
        if (component.width() < 0 || component.height() < 0) found.add("negative size: " + name(component));
        if (component instanceof ScrollContainer<?> scroll) {
            // The screens of blocks do not scroll; the cellphone may.
            int more = Reflect.get(scroll, "maxScroll");
            var screen = Minecraft.getInstance().screen;
            if (more > 0 && screen != null && !screen.getClass().getSimpleName().equals("CellScreen")) {
                found.add("scrolls by " + more + ": " + name(scroll));
            }
            Component child = Reflect.get(scroll, "child");
            walk(child, scroll, scroll);
            return;
        }
        if (component instanceof ParentComponent holder) {
            var children = holder.children();
            for (var child : children) walk(child, holder, area);
            if (holder instanceof FlowLayout) siblings(holder, children);
        }
    }

    private static boolean floating(Component c) {
        var type = c.positioning().get().type;
        return type != Positioning.Type.LAYOUT;
    }

    private static String box(Component c) {
        return " [" + c.x() + "," + c.y() + " " + c.width() + "x" + c.height() + "]";
    }

    private void siblings(ParentComponent parent, List<Component> children) {
        for (int i = 0; i < children.size(); i++) {
            var a = children.get(i);
            if (floating(a)) continue;
            for (int k = i + 1; k < children.size(); k++) {
                var b = children.get(k);
                if (floating(b) || a.width() <= 0 || a.height() <= 0 || b.width() <= 0 || b.height() <= 0) continue;
                if (a.x() < b.x() + b.width() && b.x() < a.x() + a.width() && a.y() < b.y() + b.height()
                        && b.y() < a.y() + a.height()) {
                    found.add("overlap: " + name(a) + box(a) + " and " + name(b) + box(b) + " in " + name(parent) + box(parent));
                }
            }
        }
    }

    private void bounds(Component c, ParentComponent parent, ScrollContainer<?> area) {
        boolean scrolled = area != null;
        int right = c.x() + c.width(), bottom = c.y() + c.height();
        if (!(parent instanceof ScrollContainer<?>) && !floating(c)) {
            var padding = parent.padding().get();
            int across = right - (parent.x() + parent.width() - padding.right());
            if (across > 0) found.add("past parent on the right by " + across + ": " + name(c) + box(c) + " in " + name(parent) + box(parent));
            if (c.x() < parent.x()) found.add("past parent on the left: " + name(c));
            int down = bottom - (parent.y() + parent.height() - padding.bottom());
            // A vanilla text box sits a pixel into its frame's padding, inside the frame.
            if (down > 0 && !(c instanceof io.wispforest.owo.ui.component.TextBoxComponent
                    && bottom <= parent.y() + parent.height())) found.add("past parent at the bottom by " + down + ": " + name(c));
        }
        if (c.x() < 0 || right > width) found.add("past the window sideways: " + name(c) + " x=" + c.x() + " w=" + c.width());
        if (!scrolled && (c.y() < 0 || bottom > height)) found.add("past the window up or down: " + name(c));
        if (area != null && !(c instanceof ParentComponent) && (int) Reflect.get(area, "maxScroll") > 0) {
            int bar = area.x() + area.width() - (int) Reflect.<Integer>get(area, "scrollbarThiccness");
            if (right > bar) found.add("under the scroll bar by " + (right - bar) + ": " + name(c));
        }
    }

    private static String clip(String text) {
        return text.length() > 40 ? text.substring(0, 40) + "~" : text;
    }

    private String name(Component c) {
        var words = "";
        if (c instanceof Txt t) words = t.text().getString();
        else if (c instanceof Btn b && b.label() != null) words = b.label().getString();
        else if (c instanceof Widget || c.getClass().getPackageName().startsWith("dev.trunkline")) {
            for (var field : List.of("label", "title", "name", "words")) {
                if (Reflect.has(c, field) && Reflect.get(c, field) instanceof net.minecraft.network.chat.Component m) {
                    words = m.getString();
                    break;
                }
            }
        }
        var type = c.getClass().getSimpleName().isEmpty() ? c.getClass().getSuperclass().getSimpleName()
                : c.getClass().getSimpleName();
        return type + (c.id() == null ? "" : "#" + c.id()) + (words.isEmpty() ? "" : " \"" + clip(words) + "\"");
    }

    /** A text drawn in {@code room}: cut is only all right with a tip which holds the whole of it. */
    private void cut(Component c, String part, FormattedText text, int room) {
        if (text == null || font.width(text) <= room) return;
        var whole = text.getString().strip();
        var tip = c.tooltip();
        if (tip != null && !tip.isEmpty()) return;
        found.add("cut without tooltip: " + name(c) + " " + part + " needs " + font.width(text) + " has " + room
                + " (" + clip(whole) + ")");
    }

    private void content(Component c, ScrollContainer<?> area) {
        int w = c.width();
        if (c instanceof Txt t) {
            if (w <= 0 && !t.text().getString().isEmpty()) found.add("no room for text: " + name(c));
            else if ((boolean) Reflect.get(t, "wrap")) {
                int lines = Math.max(1, font.split(t.text(), Math.max(1, w)).size());
                if (lines * 10 - 1 > c.height() && t.tooltip() == null) found.add("wrapped text taller than its box: " + name(c));
                if (w < 40 && lines > 3) found.add("text squeezed into " + w + " wide: " + name(c));
            } else cut(c, "text", t.text(), w);
            if ((int) Reflect.get(t, "colour") == Theme.BAD && !t.text().getString().isEmpty() && area != null
                    && (c.y() < area.y() || c.y() + c.height() > area.y() + area.height())) {
                found.add("error out of view: " + name(c));
            }
            return;
        }
        if (c instanceof Widget control && control.enabled() && control.narration().getString().isBlank()) found.add("nothing for the narrator: " + name(c));
        if (c instanceof Btn b) {
            var label = b.label();
            Object icon = Reflect.get(b, "icon");
            int room = w - (int) Reflect.<Integer>get(b, "padding") - (icon == null ? 0 : Icon.SIZE + 3);
            if (label != null) {
                for (var word : label.getString().split(" ")) {
                    // An address or a number has no place to break it; an ordinary word must be whole.
                    if (word.length() <= 16 && font.width(word) > room) found.add("a word is broken in two: " + name(c) + " has " + room);
                }
            }
            if (label != null && font.split(label, Math.max(1, room)).size() > (c.height() >= 26 ? 2 : 1)) {
                cut(c, "label", label, room);
            }
            return;
        }
        if (c instanceof Toggle && w < 52) found.add("toggle squeezed: " + w);
        if (c instanceof Pill p && w < font.width(p.label()) + Icon.SIZE + 11) found.add("pill squeezed: " + name(c));
        var type = c.getClass().getSimpleName();
        if (!c.getClass().getPackageName().startsWith("dev.trunkline")) return;
        switch (type) {
            case "Row" -> {
                net.minecraft.network.chat.Component title = Reflect.get(c, "title");
                net.minecraft.network.chat.Component subtitle = Reflect.get(c, "subtitle");
                net.minecraft.network.chat.Component side = Reflect.get(c, "side");
                int left = Reflect.get(c, "art") != null || Reflect.get(c, "initial") != null ? 23 : 5;
                int room = w - 5 - left;
                int badge = Reflect.get(c, "badge");
                int mark = badge > 0 ? Math.max(11, font.width(String.valueOf(badge)) + 6) + 3
                        : (boolean) Reflect.get(c, "dot") ? 9 : 0;
                cut(c, "title", title, room - (side == null ? 0 : font.width(side) + 4) - (subtitle == null ? mark : 0));
                cut(c, "subtitle", subtitle, room - mark);
            }
            case "Big" -> {
                net.minecraft.network.chat.Component label = Reflect.get(c, "label");
                int art = Reflect.get(c, "art") == null ? 0 : 15;
                int at = Math.max(3, (w - font.width(label) - art) / 2) + art;
                if (font.split(label, Math.max(1, w - 6 - art)).size() > 2) cut(c, "label", label, w - at - 2);
            }
            case "Hold" -> cut(c, "label", Reflect.get(c, "label"), w - 6);
            case "AppIcon" -> cut(c, "name", Reflect.get(c, "name"), w);
            case "Bubble" -> cut(c, "foot", Reflect.get(c, "foot"), w);
            case "Live" -> {
                net.minecraft.network.chat.Component words = Reflect.call(c, "words");
                float scale = Reflect.get(c, "scale");
                int wide = font.width(words);
                if (wide * scale > w && scale > 1) scale = Math.max(1, w / wide);
                cut(c, "line", words, (int) (w / scale));
            }
            case "Segmented" -> {
                List<net.minecraft.network.chat.Component> options = Reflect.get(c, "options");
                for (var option : options) cut(c, "choice", option, w / options.size() - 4);
            }
            case "TextInput" -> {
            }
            case "Display" -> {
                var view = Reflect.<Object>get(Minecraft.getInstance().screen, "view");
                String number = Reflect.get(view, "number");
                cut(c, "number", net.minecraft.network.chat.Component.literal(number), w - 40);
            }
            default -> {
            }
        }
    }

    /** Toasts are for a moment, but they may not lie on the fixed controls, nor reach past the screen. */
    private void toasts(Screen screen, FlowLayout root) {
        if (!Reflect.has(screen, "toastLayer")) return;
        FlowLayout layer = Reflect.get(screen, "toastLayer");
        if (layer == null) return;
        if (layer.x() < 0 || layer.x() + layer.width() > width || layer.y() < 0 || layer.y() + layer.height() > height) {
            found.add("toast past the window");
        }
        if (Reflect.has(screen, "screenColumn")) {
            Component column = Reflect.get(screen, "screenColumn");
            if (layer.x() < column.x() || layer.x() + layer.width() > column.x() + column.width()) {
                found.add("toast wider than the phone's screen");
            }
            for (var fixed : List.of("header", "actions", "footer", "navBar")) {
                // By type: the cellphone has a field of the same name which is no part of the screen.
                var holder = Reflect.part(screen, fixed, ParentComponent.class);
                if (holder == null || holder.children().isEmpty() || holder.height() <= 0) continue;
                if (overlaps(layer, holder)) found.add("toast covers the " + fixed);
            }
        }
    }

    private static boolean overlaps(Component a, Component b) {
        return a.x() < b.x() + b.width() && b.x() < a.x() + a.width() && a.y() < b.y() + b.height()
                && b.y() < a.y() + a.height();
    }

    /** A page whose fixed parts leave nothing to scroll in is as good as cut off. */
    private void room(Screen screen) {
        if (!Reflect.has(screen, "scroll")) return;
        ScrollContainer<?> scroll = Reflect.get(screen, "scroll");
        if (scroll == null) return;
        Component child = Reflect.get(scroll, "child");
        if (scroll.height() < 40 && child.height() > scroll.height()) {
            found.add("only " + scroll.height() + " high is left for the page (needs " + child.height() + ")");
        }
    }
}
