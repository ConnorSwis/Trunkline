package dev.trunkline.client.phone;

import dev.trunkline.client.ui.Icon;
import dev.trunkline.client.ui.Theme;
import dev.trunkline.client.ui.Widget;
import io.wispforest.owo.ui.base.BaseComponent;
import io.wispforest.owo.ui.core.OwoUIDrawContext;
import io.wispforest.owo.ui.core.Sizing;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.IntSupplier;
import java.util.function.Supplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.locale.Language;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.FormattedText;
import net.minecraft.util.FormattedCharSequence;
import org.lwjgl.glfw.GLFW;

/** The controls of the phone screens. Every text given to them is drawn as it is (literal or translated). */
final class Parts {
    private Parts() {
    }

    static Font font() {
        return Minecraft.getInstance().font;
    }

    /** A drawing: one of the kit's icons or one of the phone's own. */
    interface Art {
        void draw(net.minecraft.client.gui.GuiGraphics g, int x, int y, int colour);

        static Art of(Icon icon) {
            return icon::draw;
        }

        static Art of(PixelIcons icon) {
            return icon::draw;
        }
    }

    static void text(OwoUIDrawContext context, Component words, int x, int y, int room, int colour) {
        var font = font();
        FormattedText shown = words;
        if (font.width(words) > room) {
            shown = FormattedText.composite(font.substrByWidth(words, Math.max(0, room - font.width("..."))),
                    FormattedText.of("..."));
        }
        context.drawString(font, Language.getInstance().getVisualOrder(shown), x, y, colour, false);
    }

    /** One line which may change while it is on screen (a clock, a call timer, a state). */
    static final class Live extends BaseComponent {
        private final Supplier<Component> words;
        private final IntSupplier colour;
        private final float scale;

        Live(Supplier<Component> words, IntSupplier colour, float scale) {
            this.words = words;
            this.colour = colour;
            this.scale = scale;
            horizontalSizing(Sizing.fill(100));
        }

        @Override
        protected int determineHorizontalContentSize(Sizing sizing) {
            return (int) (font().width(words.get()) * scale);
        }

        @Override
        protected int determineVerticalContentSize(Sizing sizing) {
            return (int) Math.ceil(9 * scale);
        }

        Component words() {
            return words.get();
        }

        @Override
        public void mount(io.wispforest.owo.ui.core.ParentComponent parent, int x, int y) {
            super.mount(parent, x, y);
            var shown = words.get();
            float s = scale;
            int w = font().width(shown);
            if (w * s > width && s > 1) s = Math.max(1, width / w);
            if (w * s > width) tooltip(Widget.tip(shown));
        }

        @Override
        public void draw(OwoUIDrawContext context, int mouseX, int mouseY, float partialTicks, float delta) {
            var shown = words.get();
            float s = scale;
            int w = font().width(shown);
            if (w * s > width && s > 1) s = Math.max(1, width / w);
            var pose = context.pose();
            pose.pushPose();
            pose.translate(x + Math.max(0, (width - w * s) / 2), y, 0);
            pose.scale(s, s, 1);
            text(context, shown, 0, 0, (int) (width / s), colour.getAsInt());
            pose.popPose();
        }
    }

    /** An app on the home screen: a coloured tile with its drawing, a badge and its name underneath. */
    static final class AppIcon extends Widget {
        private final Art art;
        private final int tile;
        private final Component name;
        private final IntSupplier badge;
        private final Runnable action;

        AppIcon(Art art, int tile, Component name, IntSupplier badge, Runnable action) {
            this.art = art;
            this.tile = tile;
            this.name = name;
            this.badge = badge;
            this.action = action;
            sizing(Sizing.fill(100), Sizing.fixed(40));
        }

        @Override
        protected Component narrationName() {
            return name;
        }

        @Override
        protected void press(double x, double y) {
            action.run();
        }

        @Override
        protected List<Component> cutTexts() {
            var out = new ArrayList<Component>();
            ifCut(out, name, width);
            return out;
        }

        @Override
        public void draw(OwoUIDrawContext context, int mouseX, int mouseY, float partialTicks, float delta) {
            int size = 28;
            int left = x + (width - size) / 2;
            int lift = isHovered() ? 1 : 0;
            Look.tile(context, left, y + 1 - lift, size, tile, isHovered());
            var pose = context.pose();
            // The drawing's own shadow, one of its pixels down.
            pose.pushPose();
            pose.translate(left + 2, y + 5 - lift, 0);
            pose.scale(2, 2, 1);
            art.draw(context, 0, 0, 0x48000000);
            pose.popPose();
            pose.pushPose();
            pose.translate(left + 2, y + 3 - lift, 0);
            pose.scale(2, 2, 1);
            art.draw(context, 0, 0, 0xFFFFFFFF);
            pose.popPose();
            int count = badge.getAsInt();
            if (count > 0) {
                var label = count > 99 ? "99+" : String.valueOf(count);
                int w = Math.max(9, font().width(label) + 4);
                Theme.rounded(context, left + size - w + 3, y - 1, w, 11, Theme.BAD);
                context.drawString(font(), label, left + size - w + 5, y + 1, 0xFFFFFFFF, false);
            }
            int w = Math.min(width, font().width(name));
            text(context, name, x + (width - w) / 2, y + 31, width, Theme.TEXT);
        }
    }

    /** A key of the keypad: the digit, with letters under it as on a real phone. */
    static final class Key extends Widget {
        private final String digit;
        private final String letters;
        private final Runnable action;

        Key(String digit, String letters, Runnable action) {
            this.digit = digit;
            this.letters = letters;
            this.action = action;
            sizing(Sizing.expand(33), Sizing.fixed(18));
        }

        @Override
        protected Component narrationName() {
            return Component.literal(digit);
        }

        @Override
        protected void press(double x, double y) {
            action.run();
        }

        @Override
        public void draw(OwoUIDrawContext context, int mouseX, int mouseY, float partialTicks, float delta) {
            Theme.rounded(context, x, y, width, height, isHovered() ? 0xFF46536B : 0xFF2A3344);
            var font = font();
            boolean two = width >= 40 && !letters.isEmpty();
            int w = font.width(digit) + (two ? 4 + font.width(letters) : 0);
            int at = x + (width - w) / 2;
            context.drawString(font, digit, at, y + 5, Theme.TEXT, false);
            if (two) context.drawString(font, letters, at + font.width(digit) + 4, y + 5, Theme.MUTED, false);
        }
    }

    /** A large round-cornered button with a drawing and a word: answer, hang up, call. */
    static final class Big extends Widget {
        private final Art art;
        private final Component label;
        private final int colour;
        private final Runnable action;

        /** A button which only the mouse presses: no Tab, no Enter. For what a person must click themselves. */
        private boolean clickOnly;

        Big clickOnly() {
            clickOnly = true;
            return this;
        }

        @Override
        public boolean canFocus(FocusSource source) {
            return !clickOnly && super.canFocus(source);
        }

        @Override
        public boolean onKeyPress(int key, int scan, int modifiers) {
            return !clickOnly && super.onKeyPress(key, scan, modifiers);
        }

        Big(Art art, Component label, int colour, Runnable action) {
            this.art = art;
            this.label = label;
            this.colour = colour;
            this.action = action;
            sizing(Sizing.fill(100), Sizing.fixed(20));
        }

        Component label() {
            return label;
        }

        @Override
        protected Component narrationName() {
            return label;
        }

        @Override
        protected void press(double x, double y) {
            action.run();
        }

        private int room() {
            return Math.max(1, width - 6 - (art == null ? 0 : 15));
        }

        @Override
        protected List<Component> cutTexts() {
            return font().width(label) > room() && font().split(label, room()).size() > 2 ? List.of(label)
                    : List.of();
        }

        @Override
        public void draw(OwoUIDrawContext context, int mouseX, int mouseY, float partialTicks, float delta) {
            int face = !enabled ? 0xFF2A303C : isHovered() ? colour : Theme.shade(colour, 0.82f);
            Theme.rounded(context, x, y, width, height, face);
            int w = font().width(label) + (art == null ? 0 : 15);
            int at = x + Math.max(3, (width - w) / 2);
            int ink = enabled ? 0xFFFFFFFF : Theme.MUTED;
            if (art != null) {
                art.draw(context, at, y + (height - 12) / 2, ink);
                at += 15;
            }
            if (font().width(label) <= room()) {
                text(context, label, at, y + (height - 8) / 2, x + width - at - 2, ink);
                return;
            }
            var lines = font().split(label, room());
            int left = art == null ? x + 3 : x + 18;
            int line = y + (height - 10 * Math.min(2, lines.size()) + 2) / 2;
            for (int i = 0; i < Math.min(2, lines.size()); i++) {
                context.drawString(font(), lines.get(i), left, line + i * 10, ink, false);
            }
        }
    }

    /**
     * Confirming: the mouse button is held on it for a second while it fills up. Letting go or moving off
     * starts again. Only the mouse does this.
     */
    static final class Hold extends Widget {
        static final long MILLIS = 1000;
        /** Counts releases of the button: the screen is told of them, the game keeps no state for screens. */
        private static int releases;
        private int heldFrom;

        static void released() {
            releases++;
        }

        private final Component label;
        private final Runnable action;
        private long start;

        Hold(Component label, Runnable action) {
            this.label = label;
            this.action = action;
            sizing(Sizing.fill(100), Sizing.fixed(22));
        }

        Component label() {
            return label;
        }

        @Override
        protected Component narrationName() {
            return label;
        }

        @Override
        protected void press(double x, double y) {
            start = System.currentTimeMillis();
            heldFrom = releases;
        }

        @Override
        public boolean canFocus(FocusSource source) {
            return false;
        }

        @Override
        protected List<Component> cutTexts() {
            var out = new ArrayList<Component>();
            ifCut(out, label, width - 6);
            return out;
        }

        @Override
        public boolean onKeyPress(int key, int scan, int modifiers) {
            return false;
        }

        @Override
        public void draw(OwoUIDrawContext context, int mouseX, int mouseY, float partialTicks, float delta) {
            if (start != 0 && (!isHovered() || heldFrom != releases)) start = 0;
            float done = start == 0 ? 0 : Math.min(1, (System.currentTimeMillis() - start) / (float) MILLIS);
            Theme.rounded(context, x, y, width, height, enabled ? 0xFF1F6B44 : 0xFF2A303C);
            if (done > 0) Theme.rounded(context, x, y, Math.max(4, (int) (width * done)), height, 0xFF35C779);
            int w = Math.min(width - 6, font().width(label));
            text(context, label, x + (width - w) / 2, y + (height - 8) / 2, width - 6,
                    enabled ? 0xFFFFFFFF : Theme.MUTED);
            if (done >= 1) {
                start = 0;
                action.run();
            }
        }
    }

    /** A small square button with a drawing only; its tooltip says what it does. */
    static final class Mini extends Widget {
        private final Art art;
        private final IntSupplier colour;
        private final Runnable action;

        Mini(Art art, Component tooltip, IntSupplier colour, Runnable action) {
            this.art = art;
            this.colour = colour;
            this.action = action;
            sizing(Sizing.fixed(16), Sizing.fixed(16));
            tooltip(tooltip);
        }

        Mini(Art art, Component tooltip, Runnable action) {
            this(art, tooltip, () -> Theme.TEXT, action);
        }

        @Override
        protected void press(double x, double y) {
            action.run();
        }

        @Override
        public void draw(OwoUIDrawContext context, int mouseX, int mouseY, float partialTicks, float delta) {
            if (isHovered()) Theme.rounded(context, x, y, width, height, 0xFF3A465C);
            art.draw(context, x + 2, y + 2, enabled ? colour.getAsInt() : 0xFF566075);
        }
    }

    /** A list entry: drawing or initial, a name, a line under it, something small on the right. */
    static final class Row extends Widget {
        private Art art;
        private String initial;
        private int tile = 0xFF44506A;
        private final Component title;
        private Component subtitle;
        private int subtitleColour = Theme.MUTED;
        private Component side;
        private int badge;
        private boolean dot;
        private final Runnable action;

        Row(Component title, Runnable action) {
            this.title = title;
            this.action = action;
            sizing(Sizing.fill(100), Sizing.fixed(24));
            if (action == null) enabled(false);
        }

        Row art(Art art, int tile) {
            this.art = art;
            this.tile = tile;
            return this;
        }

        /** Whether the tile is a person's, which is round. */
        private boolean person;

        Row initial(String name) {
            person = true;
            if (name.isEmpty()) return art(Art.of(PixelIcons.PERSON), 0xFF44506A);
            this.initial = name.substring(0, name.offsetByCodePoints(0, 1)).toUpperCase(java.util.Locale.ROOT);
            this.tile = Look.colour(name);
            return this;
        }

        Row subtitle(Component subtitle) {
            this.subtitle = subtitle;
            return this;
        }

        Row subtitle(Component subtitle, int colour) {
            this.subtitle = subtitle;
            this.subtitleColour = colour;
            return this;
        }

        Row side(Component side) {
            this.side = side;
            return this;
        }

        /** A small mark for something not yet read. */
        Row dot() {
            dot = true;
            return this;
        }

        Row badge(int badge) {
            this.badge = badge;
            return this;
        }

        Component title() {
            return title;
        }

        @Override
        public boolean canFocus(FocusSource source) {
            return action != null;
        }

        @Override
        protected Component narrationName() {
            return subtitle == null ? title : title.copy().append(", ").append(subtitle);
        }

        @Override
        protected void press(double x, double y) {
            if (action != null) action.run();
        }

        private int textLeft() {
            return art != null || initial != null ? 23 : 5;
        }

        @Override
        protected List<Component> cutTexts() {
            var font = font();
            int room = width - 5 - textLeft();
            int badgeWidth = badge > 0 ? Math.max(11, font.width(String.valueOf(badge)) + 6) + 3 : dot ? 9 : 0;
            var out = new ArrayList<Component>();
            ifCut(out, title, room - (side == null ? 0 : font.width(side) + 4) - (subtitle == null ? badgeWidth : 0));
            ifCut(out, subtitle, room - badgeWidth);
            return out;
        }

        @Override
        public void draw(OwoUIDrawContext context, int mouseX, int mouseY, float partialTicks, float delta) {
            Theme.rounded(context, x, y, width, height, isHovered() && action != null ? 0xF0303B50 : 0xD8202835);
            int left = x + 5;
            if (art != null || initial != null) {
                // People are round, things are square.
                if (person) context.drawManaged(() -> Look.disc(context, x + 11, y + 12, 8, tile));
                else Theme.rounded(context, x + 3, y + 4, 16, 16, tile);
                if (art != null) art.draw(context, x + 5, y + 6, 0xFFFFFFFF);
                else context.drawString(font(), initial, x + 11 - font().width(initial) / 2, y + 8, 0xFFFFFFFF, false);
                left = x + 23;
            }
            var font = font();
            int right = x + width - 5;
            int sideWidth = side == null ? 0 : font.width(side) + 4;
            // With one line only, the badge stands beside the title and takes its room from it.
            int beside = subtitle == null && badge > 0 ? Math.max(11, font.width(String.valueOf(badge)) + 6) + 3 : 0;
            text(context, title, left, subtitle == null ? y + 8 : y + 3, right - left - sideWidth - beside,
                    action == null && !active ? Theme.MUTED : Theme.TEXT);
            if (side != null) context.drawString(font, side, right - sideWidth + 4, y + 4, Theme.MUTED, false);
            int badgeWidth = 0;
            if (badge > 0) {
                var label = String.valueOf(badge);
                badgeWidth = Math.max(11, font.width(label) + 6);
                int badgeTop = subtitle == null ? y + 7 : y + 12;
                Theme.rounded(context, right - badgeWidth, badgeTop, badgeWidth, 10, Theme.BAD);
                context.drawString(font, label, right - badgeWidth / 2 - font.width(label) / 2, badgeTop + 1, 0xFFFFFFFF,
                        false);
                badgeWidth += 3;
            } else if (dot) {
                Theme.rounded(context, right - 6, y + 14, 6, 6, PhoneShell.ACCENT);
                badgeWidth = 9;
            }
            if (subtitle != null) text(context, subtitle, left, y + 14, right - left - badgeWidth, subtitleColour);
        }

        private boolean active;

        /** Draws the title bright even without an action. */
        Row plain() {
            this.active = true;
            return this;
        }
    }

    /** One message of a conversation. */
    static final class Bubble extends Widget {
        private final Component words;
        private final Component foot;
        private final int footColour;
        private final boolean own;
        private final Runnable action;

        Bubble(Component words, Component foot, int footColour, boolean own, Runnable action) {
            this.words = words;
            this.foot = foot;
            this.footColour = footColour;
            this.own = own;
            this.action = action;
            horizontalSizing(Sizing.fill(100));
        }

        Component words() {
            return words;
        }

        Component foot() {
            return foot;
        }

        private int room() {
            return Math.max(20, width - 22);
        }

        /** The words split for {@link #splitFor}: kept, because it is asked for on every frame. */
        private List<FormattedCharSequence> split;
        private int splitFor, inner;

        private List<FormattedCharSequence> lines() {
            if (split == null || splitFor != width) {
                splitFor = width;
                split = font().split(words, room() - 10);
                inner = split.stream().mapToInt(font()::width).max().orElse(0);
            }
            return split;
        }

        /** A new layout or new resources: split anew. */
        @Override
        public void mount(io.wispforest.owo.ui.core.ParentComponent parent, int x, int y) {
            split = null;
            super.mount(parent, x, y);
        }

        @Override
        protected int determineVerticalContentSize(Sizing sizing) {
            return lines().size() * 9 + 8 + 10;
        }

        @Override
        protected void press(double x, double y) {
            action.run();
        }

        @Override
        protected List<Component> cutTexts() {
            var out = new ArrayList<Component>();
            ifCut(out, foot, width);
            return out;
        }

        @Override
        public void draw(OwoUIDrawContext context, int mouseX, int mouseY, float partialTicks, float delta) {
            var font = font();
            var lines = lines();
            int w = Math.min(room(), inner + 10);
            int h = lines.size() * 9 + 7;
            int left = own ? x + width - w : x;
            int face = own ? 0xFF2F6FB0 : 0xFF333C4E;
            if (isHovered()) face = own ? 0xFF3A7FC6 : 0xFF424D63;
            Theme.rounded(context, left, y, w, h, face);
            context.drawManaged(() -> {
                int at = y + 4;
                for (var line : lines) {
                    context.drawString(font, line, left + 5, at, 0xFFFFFFFF, false);
                    at += 9;
                }
            });
            int footWidth = Math.min(width, font.width(foot));
            text(context, foot, own ? x + width - footWidth : x, y + h + 1, width, footColour);
        }
    }

    /**
     * A paragraph of a web page: words wrap, links are underlined and followed by a click. With the keyboard,
     * Left and Right choose a link and Enter follows it.
     */
    static final class Rich extends Widget {
        record Run(String text, String link) {
        }

        /** {@code width} of the text; {@code line} of the underline below it, if it is a link. */
        private record Word(String text, int link, int x, int y, int width, int line) {
        }

        private final List<Run> runs;
        private final List<String> links = new ArrayList<>();
        private final int colour;
        private final Consumer<String> follow;
        private int chosen;
        /** The words as laid out for {@link #laidFor}: kept, because they are asked for on every frame. */
        private List<Word> laid;
        private int laidFor;

        Rich(List<Run> runs, int colour, Consumer<String> follow) {
            this.runs = runs;
            this.colour = colour;
            this.follow = follow;
            for (var run : runs) if (!run.link().isEmpty()) links.add(run.link());
            horizontalSizing(Sizing.fill(100));
            if (links.isEmpty()) enabled(false);
        }

        /** The link which the keys stand on. */
        @Override
        protected Component narrationName() {
            var linked = runs.stream().filter(r -> !r.link().isEmpty()).toList();
            return linked.isEmpty() ? null : Component.literal(linked.get(Math.min(chosen, linked.size() - 1)).text());
        }

        List<String> links() {
            return links;
        }

        private List<Word> layout() {
            if (laid == null || laidFor != width) {
                laidFor = width;
                laid = lay();
            }
            return laid;
        }

        /** A new layout or new resources: measure anew. */
        @Override
        public void mount(io.wispforest.owo.ui.core.ParentComponent parent, int x, int y) {
            laid = null;
            super.mount(parent, x, y);
        }

        private List<Word> lay() {
            var out = new ArrayList<Word>();
            var font = font();
            int room = Math.max(10, width);
            int at = 0, line = 0, link = -1;
            for (var run : runs) {
                int index = run.link().isEmpty() ? -1 : ++link;
                for (var part : run.text().split("(?<= )|(?=\n)|(?<=\n)")) {
                    if (part.isEmpty()) continue;
                    if (part.equals("\n")) {
                        at = 0;
                        line++;
                        continue;
                    }
                    var rest = part;
                    while (!rest.isEmpty()) {
                        if (at > 0 && at + font.width(rest.stripTrailing()) > room) {
                            at = 0;
                            line++;
                        }
                        var piece = font.plainSubstrByWidth(rest, room);
                        if (piece.isEmpty() || rest.stripTrailing().length() <= piece.length()) piece = rest;
                        int wide = font.width(piece);
                        out.add(new Word(piece, index, at, line * 10, wide, wide));
                        at += wide;
                        rest = rest.substring(piece.length());
                    }
                }
            }
            // One line under a whole link, the spaces between its words included: not after its last word.
            for (int i = 0; i < out.size(); i++) {
                var word = out.get(i);
                if (word.link() < 0) continue;
                var next = i + 1 < out.size() ? out.get(i + 1) : null;
                if (next != null && next.link() == word.link() && next.y() == word.y()) continue;
                out.set(i, new Word(word.text(), word.link(), word.x(), word.y(), word.width(),
                        font.width(word.text().stripTrailing())));
            }
            return out;
        }

        @Override
        protected int determineVerticalContentSize(Sizing sizing) {
            var words = layout();
            return words.isEmpty() ? 9 : words.getLast().y() + 9;
        }

        @Override
        public boolean canFocus(FocusSource source) {
            return !links.isEmpty();
        }

        @Override
        protected void press(double mouseX, double mouseY) {
        }

        @Override
        public boolean onMouseDown(double mouseX, double mouseY, int button) {
            if (button != 0) return false;
            for (var word : layout()) {
                if (word.link() >= 0 && mouseX >= word.x() && mouseX < word.x() + word.width()
                        && mouseY >= word.y() && mouseY < word.y() + 10) {
                    Theme.click();
                    follow.accept(links.get(word.link()));
                    return true;
                }
            }
            return true;
        }

        @Override
        public boolean onKeyPress(int key, int scan, int modifiers) {
            if (links.isEmpty()) return false;
            if (key == GLFW.GLFW_KEY_LEFT || key == GLFW.GLFW_KEY_RIGHT) {
                chosen = Math.floorMod(chosen + (key == GLFW.GLFW_KEY_LEFT ? -1 : 1), links.size());
                return true;
            }
            if (key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER) {
                Theme.click();
                follow.accept(links.get(chosen));
                return true;
            }
            return false;
        }

        @Override
        public void draw(OwoUIDrawContext context, int mouseX, int mouseY, float partialTicks, float delta) {
            var font = font();
            var words = layout();
            // All the words in one draw call, then all the underlines in another.
            context.drawManaged(() -> {
                for (var word : words) {
                    context.drawString(font, word.text(), x + word.x(), y + word.y(), ink(word), false);
                }
            });
            if (links.isEmpty()) return;
            context.drawManaged(() -> {
                for (var word : words) {
                    if (word.link() < 0) continue;
                    context.fill(x + word.x(), y + word.y() + 8, x + word.x() + word.line(), y + word.y() + 9,
                            ink(word));
                }
            });
        }

        private int ink(Word word) {
            if (word.link() < 0) return colour;
            return isFocused() && word.link() == chosen ? 0xFFFFFFFF : 0xFF7DB8FF;
        }
    }

    /** A picture from a page, in the sixteen computer colours. */
    static final class Picture extends BaseComponent {
        private final int columns;
        private final List<String> bg;
        private final List<PictureRuns.Run> runs;

        Picture(int columns, List<String> text, List<String> fg, List<String> bg) {
            this.columns = columns;
            this.bg = bg;
            this.runs = PictureRuns.of(columns, text, fg, bg);
            horizontalSizing(Sizing.fill(100));
        }

        /** Cells are 2 by 3 pixels times this. */
        private int unit() {
            return Math.max(1, Math.min(4, width / Math.max(1, columns * 2)));
        }

        @Override
        protected int determineVerticalContentSize(Sizing sizing) {
            return bg.size() * 3 * unit();
        }

        @Override
        public void draw(OwoUIDrawContext context, int mouseX, int mouseY, float partialTicks, float delta) {
            int u = unit();
            int shown = Math.min(columns, width / (2 * u));
            int left = x + (width - shown * 2 * u) / 2;
            // Only what the scrolling page shows is drawn: a long page is mostly out of sight.
            int top = Integer.MIN_VALUE, bottom = Integer.MAX_VALUE;
            for (var up = parent(); up != null; up = up.parent()) {
                if (up instanceof io.wispforest.owo.ui.container.ScrollContainer<?> scroll) {
                    top = scroll.y();
                    bottom = scroll.y() + scroll.height();
                    break;
                }
            }
            int from = top, to = bottom;
            // The whole picture in one draw call, not one for each of its runs.
            context.drawManaged(() -> runs(context, u, left, shown, from, to));
        }

        private void runs(OwoUIDrawContext context, int u, int left, int shown, int top, int bottom) {
            for (var run : runs) {
                // The runs go down row by row: once a row starts below the page, so do all that follow.
                if (y + run.y() / 3 * 3 * u >= bottom) break;
                int ry = y + run.y() * u;
                if (ry >= bottom || ry + run.height() * u <= top) continue;
                if (run.x() >= shown * 2) continue;
                context.fill(left + run.x() * u, ry, left + Math.min(shown * 2, run.x() + run.width()) * u,
                        ry + run.height() * u, run.colour());
            }
        }
    }

    /** A web app's icon: nfp text of at most 16 by 16, drawn into the 12 by 12 of the other drawings. */
    static Art icon(String nfp) {
        var picture = nfp.isEmpty() ? null : dev.trunkline.mod.cell.web.Pictures.parse("nfp", nfp);
        if (picture == null || picture.width() > 16 || picture.bg().size() > 16) return null;
        int size = Math.max(picture.width(), picture.bg().size());
        var runs = PictureRuns.of(picture.width(), picture.text(), picture.fg(), picture.bg());
        return (g, x, y, colour) -> {
            var pose = g.pose();
            pose.pushPose();
            pose.translate(x, y, 0);
            // Each cell of the icon is one square pixel, not a computer's tall character cell.
            pose.scale(12f / size, 12f / size, 1);
            g.drawManaged(() -> {
                for (var run : runs) g.fill(run.x() / 2, run.y() / 3, (run.x() + run.width()) / 2,
                        run.y() / 3 + 1, run.colour());
            });
            pose.popPose();
        };
    }

    /** A wallpaper to choose. */
    static final class Swatch extends Widget {
        private final int index;
        private final boolean chosen;
        private final Runnable action;

        Swatch(int index, boolean chosen, Runnable action) {
            this.index = index;
            this.chosen = chosen;
            this.action = action;
            // Four to a row: 25 percent each rounds up to 2 pixels more than a narrow screen has.
            sizing(Sizing.expand(24), Sizing.fixed(34));
        }

        @Override
        protected void press(double x, double y) {
            action.run();
        }

        @Override
        public void draw(OwoUIDrawContext context, int mouseX, int mouseY, float partialTicks, float delta) {
            Look.wallpaper(context, index, x + 1, y + 1, width - 2, height - 2);
            context.renderOutline(x, y, width, height, chosen ? 0xFFFFFFFF : isHovered() ? 0xFF9DA9BD : 0xFF2A3344);
            if (chosen) Icon.CHECK.draw(context, x + (width - 12) / 2, y + (height - 12) / 2, 0xFFFFFFFF);
        }
    }
}
