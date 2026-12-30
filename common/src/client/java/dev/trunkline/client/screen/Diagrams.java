package dev.trunkline.client.screen;

import static dev.trunkline.client.ui.Theme.t;

import dev.trunkline.client.ui.DeviceArt;
import dev.trunkline.client.ui.Icon;
import dev.trunkline.client.ui.Theme;
import io.wispforest.owo.ui.base.BaseComponent;
import io.wispforest.owo.ui.core.OwoUIDrawContext;
import io.wispforest.owo.ui.core.Sizing;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.locale.Language;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.FormattedText;
import net.minecraft.world.item.ItemStack;

/** The drawings of the overview pages: what is connected to what, seen at a glance. */
final class Diagrams {
    private Diagrams() {
    }

    private static Font font() {
        return Minecraft.getInstance().font;
    }

    /** {@code text} centred on {@code middle}, cut to {@code room} pixels. */
    static void centred(OwoUIDrawContext g, FormattedText text, int middle, int y, int room, int colour) {
        var font = font();
        var shown = text;
        if (font.width(text) > room) {
            shown = FormattedText.composite(font.substrByWidth(text, Math.max(0, room - font.width("..."))),
                    FormattedText.of("..."));
        }
        g.drawString(font, Language.getInstance().getVisualOrder(shown), middle - font.width(shown) / 2, y, colour,
                false);
    }

    /** A stretch of cable from left to right; with {@code moving} packets run along it. */
    static void wire(OwoUIDrawContext g, int from, int to, int y, int colour, boolean solid, boolean moving) {
        if (to <= from) return;
        if (solid) {
            g.fill(from, y - 1, to, y + 1, colour);
            g.fill(from, y + 1, to, y + 2, Theme.shade(colour, 0.45f));
        } else {
            for (int at = from; at < to; at += 6) g.fill(at, y - 1, Math.min(to, at + 3), y + 1, colour);
        }
        if (moving) {
            int phase = (int) (net.minecraft.Util.getMillis() / 60 % 12);
            for (int at = from + phase; at < to - 2; at += 12) g.fill(at, y - 1, at + 3, y + 1, 0xFFFFFFFF);
        }
    }

    /** One station of a {@link Chain}. {@code state} is the colour of its lamp, 0 for none. */
    record End(Supplier<ItemStack> art, Icon icon, Component title, Component line, int state, boolean real) {
    }

    /** The connection between two stations. */
    record Link(int colour, boolean solid, boolean moving, Component label) {
    }

    /** Stations in a row with the connections between them: a path read from left to right. */
    static final class Chain extends BaseComponent {
        private static final int HEIGHT = 62;
        private final List<End> ends;
        private final List<Link> links;
        private final int accent;

        Chain(List<End> ends, List<Link> links, int accent) {
            this.ends = ends;
            this.links = links;
            this.accent = accent;
            sizing(Sizing.fill(100), Sizing.fixed(HEIGHT));
            var tip = Component.empty();
            for (var end : ends) {
                if (!tip.getSiblings().isEmpty()) tip.append("\n");
                tip.append(end.title()).append(": ").append(end.line());
            }
            tooltip(dev.trunkline.client.ui.Widget.tip(tip));
        }

        @Override
        public void draw(OwoUIDrawContext g, int mouseX, int mouseY, float partialTicks, float delta) {
            int gap = links.stream().anyMatch(l -> l.label() != null) ? 62 : 26;
            int box = (width - gap * (ends.size() - 1)) / ends.size();
            for (int i = 0; i < ends.size(); i++) {
                var end = ends.get(i);
                int left = x + i * (box + gap);
                Theme.framed(g, left, y, box, HEIGHT, end.real() ? Theme.CARD : Theme.FIELD,
                        end.real() ? Theme.shade(accent, 0.75f) : Theme.BORDER);
                DeviceArt.draw(g, end.art() == null ? null : end.art().get(), end.icon(),
                        end.real() ? accent : Theme.OFF, left + box / 2, y + 18, 1.5f);
                if (end.state() != 0) Theme.lamp(g, left + box - 9, y + 5, end.state(), true);
                centred(g, end.title(), left + box / 2, y + 36, box - 6, end.real() ? Theme.TEXT : Theme.MUTED);
                centred(g, end.line(), left + box / 2, y + 48, box - 6, Theme.MUTED);
                if (i < links.size()) {
                    var link = links.get(i);
                    wire(g, left + box + 1, left + box + gap - 1, y + 24, link.colour(), link.solid(), link.moving());
                    if (link.label() != null) {
                        centred(g, link.label(), left + box + gap / 2, y + 12, gap - 2, link.colour());
                    }
                }
            }
        }
    }

    /** A connected device of a {@link RangeMap}. */
    record Dot(Component name, int distance, String id) {
    }

    /**
     * The station seen from above with three rings of its range. A device stands at its true distance; the screen
     * is not told its direction, so each has a fixed bearing of its own.
     */
    static final class RangeMap extends BaseComponent {
        private final int range;
        private final List<Dot> dots;
        private final int accent;
        private final Supplier<ItemStack> art;

        RangeMap(int range, List<Dot> dots, int accent, Supplier<ItemStack> art, int side) {
            this.range = Math.max(1, range);
            this.dots = dots;
            this.accent = accent;
            this.art = art;
            sizing(Sizing.fixed(side), Sizing.fixed(side));
        }

        private static void disc(OwoUIDrawContext g, int cx, int cy, int r, int colour) {
            for (int dy = -r; dy <= r; dy++) {
                int half = (int) Math.sqrt(r * r - dy * dy);
                g.fill(cx - half, cy + dy, cx + half + 1, cy + dy + 1, colour);
            }
        }

        @Override
        public void draw(OwoUIDrawContext g, int mouseX, int mouseY, float partialTicks, float delta) {
            int cx = x + width / 2, cy = y + height / 2, r = width / 2 - 2;
            var tip = new ArrayList<Component>();
            g.drawManaged(() -> {
                Theme.sunken(g, x, y, width, height);
                for (int ring = 3; ring >= 1; ring--) {
                    int at = r * ring / 3;
                    disc(g, cx, cy, at, Theme.mix(Theme.FIELD, accent, 0.55f));
                    disc(g, cx, cy, at - 1, Theme.mix(Theme.FIELD, accent, 0.06f + 0.08f * (4 - ring)));
                }
            });
            DeviceArt.draw(g, art.get(), Icon.WIFI, accent, cx, cy, 1.25f);
            g.pose().pushPose();
            g.pose().translate(0, 0, 5);
            for (var dot : dots) {
                double angle = Math.floorMod(dot.id().hashCode(), 360) * Math.PI / 180;
                double out = 11 + (r - 15) * Math.min(dot.distance(), range) / (double) range;
                int px = cx + (int) Math.round(Math.cos(angle) * out);
                int py = cy + (int) Math.round(Math.sin(angle) * out);
                g.fill(px - 3, py - 3, px + 3, py + 3, 0xFF0E1218);
                g.fill(px - 2, py - 2, px + 2, py + 2, Theme.LIGHT_IDLE);
                if (Math.abs(mouseX - px) <= 3 && Math.abs(mouseY - py) <= 3) {
                    tip.add(t("wl.meter.device", dot.name(), dot.distance()));
                }
            }
            var end = t("wl.blocks", range);
            g.fill(x + width - 5 - font().width(end), y + height - 11, x + width - 1, y + height - 1, Theme.FIELD);
            g.drawString(font(), end, x + width - 3 - font().width(end), y + height - 10, Theme.MUTED, false);
            g.pose().popPose();
            if (!tip.isEmpty()) g.renderTooltip(font(), tip.getFirst(), mouseX, mouseY);
        }
    }

    /** One socket of a {@link Faceplate}. */
    record Socket(Component side, Component what, Icon icon, boolean linked) {
    }

    /** The front of a switch: six sockets, what is plugged into each and a lamp over it. */
    static final class Faceplate extends BaseComponent {
        private static final int HEIGHT = 62;
        private final List<Socket> sockets;
        private final int accent;

        Faceplate(List<Socket> sockets, int accent) {
            this.sockets = sockets;
            this.accent = accent;
            sizing(Sizing.fill(100), Sizing.fixed(HEIGHT));
        }

        @Override
        public void draw(OwoUIDrawContext g, int mouseX, int mouseY, float partialTicks, float delta) {
            Theme.raised(g, x, y, width, HEIGHT, 0xFF2C3444);
            g.fill(x + 3, y + 1, x + width - 3, y + 3, accent);
            int cell = (width - 6) / Math.max(1, sockets.size());
            Socket over = null;
            for (int i = 0; i < sockets.size(); i++) {
                var socket = sockets.get(i);
                int left = x + 3 + i * cell, mid = left + cell / 2;
                centred(g, socket.side(), mid, y + 7, cell - 2, Theme.TEXT);
                // The jack: a recess with the notch of a network plug under it.
                Theme.sunken(g, mid - 12, y + 18, 24, 20);
                g.fill(mid - 5, y + 38, mid + 5, y + 40, 0xFF05070A);
                socket.icon().draw(g, mid - Icon.SIZE / 2, y + 22, socket.linked() ? accent : 0xFF4A5468);
                Theme.lamp(g, mid - 2, y + 43, Theme.LIGHT_IDLE, socket.linked());
                centred(g, socket.what(), mid, y + 51, cell - 2, socket.linked() ? Theme.TEXT : Theme.MUTED);
                if (mouseX >= left && mouseX < left + cell && mouseY >= y && mouseY < y + HEIGHT) over = socket;
            }
            if (over != null) g.renderTooltip(font(), NetScreen.joined(over.side(), over.what()), mouseX, mouseY);
        }
    }

    /** The front of a server rack: eight blades, lit for what it keeps running. */
    static final class Blades extends BaseComponent {
        private static final int COUNT = 8;
        private static final int HEIGHT = 46;
        private final List<Icon> filled;
        private final boolean active;
        private final int accent;

        Blades(List<Icon> filled, boolean active, int accent) {
            this.filled = filled;
            this.active = active;
            this.accent = accent;
            sizing(Sizing.fill(100), Sizing.fixed(HEIGHT));
        }

        @Override
        public void draw(OwoUIDrawContext g, int mouseX, int mouseY, float partialTicks, float delta) {
            Theme.sunken(g, x, y, width, HEIGHT);
            int cell = (width - 8) / COUNT;
            for (int i = 0; i < COUNT; i++) {
                int left = x + 4 + i * cell;
                boolean used = i < filled.size();
                Theme.raised(g, left + 1, y + 4, cell - 2, HEIGHT - 8, used ? 0xFF343E52 : 0xFF161B24);
                if (!used) continue;
                Theme.lamp(g, left + cell / 2 - 2, y + 9, active ? Theme.LIGHT_IDLE : Theme.LIGHT_OFF, active);
                filled.get(i).draw(g, left + cell / 2 - Icon.SIZE / 2, y + 18, active ? accent : Theme.OFF);
                for (int slit = 0; slit < 3; slit++) {
                    g.fill(left + 5, y + 32 + slit * 3, left + cell - 5, y + 33 + slit * 3, 0xFF10141B);
                }
            }
            if (filled.isEmpty()) centred(g, t("diagram.no_computers"), x + width / 2, y + 19, width - 16, Theme.MUTED);
        }
    }
}
