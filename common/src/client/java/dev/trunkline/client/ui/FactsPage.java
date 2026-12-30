package dev.trunkline.client.ui;

import dev.trunkline.mod.block.Lights;
import dev.trunkline.mod.gui.screen.FactsPackets;
import dev.trunkline.mod.gui.screen.FactsView;
import dev.trunkline.mod.gui.screen.Health;
import dev.trunkline.platform.ClientPayloadSink;
import dev.trunkline.platform.ClientPlatform;
import io.wispforest.owo.ui.base.BaseComponent;
import io.wispforest.owo.ui.container.Containers;
import io.wispforest.owo.ui.container.FlowLayout;
import io.wispforest.owo.ui.core.Insets;
import io.wispforest.owo.ui.core.OwoUIDrawContext;
import io.wispforest.owo.ui.core.Sizing;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;

/**
 * The Facts page every device screen has: what the block is for, what it connects to, its exact figures as the
 * server enforces them, and what its lights and its comparator output mean, with the present state marked. A
 * screen keeps one, calls {@link #tick} and rebuilds what {@link #build} filled when told to.
 */
public final class FactsPage {
    private static FactsView last;
    private static FactsPage listening;

    private final BlockPos pos;
    private final int accent;
    private final Runnable changed;
    private int tab;
    private int turned;
    private int ticks;

    public FactsPage(BlockPos pos, int accent, Runnable changed) {
        this.pos = pos;
        this.accent = accent;
        this.changed = changed;
    }

    /** Called by {@link DeviceNote#payloads}. */
    static void payloads(ClientPayloadSink sink) {
        sink.on(FactsPackets.Info.TYPE, info -> {
            boolean news = !info.view().equals(last);
            last = info.view();
            if (news && listening != null && listening.pos.equals(info.view().pos())) listening.changed.run();
        });
    }

    /** Asks the server; call when the page is opened. */
    public void open() {
        listening = this;
        ticks = 0;
        ask();
    }

    private void ask() {
        if (ClientPlatform.get().canSend(FactsPackets.Ask.TYPE)) ClientPlatform.get().send(new FactsPackets.Ask(pos));
    }

    /** Once a client tick while the page shows: figures such as the comparator's follow the block. */
    public void tick() {
        listening = this;
        if (++ticks % 20 == 0) ask();
    }

    private FactsView view() {
        return last != null && last.pos().equals(pos) ? last : null;
    }

    /** The value of one figure of the block at {@code pos}, if the server has told it; else null. */
    public static Component figure(BlockPos pos, String label) {
        if (last == null || !last.pos().equals(pos)) return null;
        return last.rows().stream().filter(r -> r.label().key().equals(label)).findFirst()
                .map(r -> message(r.value())).orElse(null);
    }

    private static Component message(Health.Msg msg) {
        Object[] args = msg.args().stream()
                .map(a -> a.startsWith("@") ? (Object) Component.translatable(a.substring(1)) : a).toArray();
        return Component.translatable(msg.key(), args);
    }

    /** A sentence for this kind of block, or the one which is true of every device. */
    private static Component words(String kind, String part, Object... args) {
        var own = "gui.trunkline.facts." + kind + "." + part;
        return Component.translatable(I18n.exists(own) ? own : "gui.trunkline.facts." + part, args);
    }

    public static Component help() {
        return Theme.t("facts.help");
    }

    /**
     * Fills {@code body}. {@code columns} is how many figures stand side by side and {@code rows} how many lines of
     * them a page holds.
     */
    public void build(FlowLayout body, int columns, int rows) {
        var view = view();
        // A narrow page holds less, so there the comparator has a tab of its own.
        boolean narrow = columns < 3;
        var names = new java.util.ArrayList<Component>();
        names.add(Theme.t(narrow ? "facts.tab.short.block" : "facts.tab.block"));
        names.add(Theme.t(narrow ? "facts.tab.short.lights" : "facts.tab.lights"));
        if (narrow) names.add(Theme.t("facts.tab.short.redstone"));
        tab = Math.clamp(tab, 0, names.size() - 1);
        var tabs = new Tabs(names, tab, accent, next -> {
            tab = next;
            changed.run();
        });
        tabs.id("facts-tabs");
        body.child(tabs);
        if (view == null) {
            body.child(Txt.wrapped(Theme.t("facts.loading"), Theme.MUTED));
            return;
        }
        if (tab == 0) {
            block(body, view, columns, rows);
        } else if (tab == 1) {
            lights(body, view, narrow);
            if (!narrow) redstone(body, view);
        } else {
            redstone(body, view);
        }
    }

    private void block(FlowLayout body, FactsView view, int columns, int rows) {
        var kind = view.kind();
        body.child(Txt.wrapped(words(kind, "what"), Theme.TEXT).atMost(columns > 2 ? 2 : 4));
        body.child(Txt.wrapped(Theme.t("facts.connects", words(kind, "connects")), Theme.MUTED)
                .atMost(columns > 2 ? 2 : 3));
        int each = columns * rows;
        int pages = Math.max(1, (view.rows().size() + each - 1) / each);
        turned = Math.clamp(turned, 0, pages - 1);
        var shown = view.rows().subList(turned * each, Math.min(view.rows().size(), (turned + 1) * each));
        var grid = Ui.column();
        grid.gap(1);
        for (int from = 0; from < shown.size(); from += columns) {
            var line = Ui.row();
            line.gap(2);
            for (int i = 0; i < columns; i++) {
                var cell = Containers.verticalFlow(Sizing.expand(100 / columns), Sizing.content());
                if (from + i < shown.size()) {
                    var row = shown.get(from + i);
                    cell.padding(Insets.of(1, 1, 4, 2));
                    cell.gap(0);
                    cell.surface((context, c) -> Theme.sunken(context, c.x(), c.y(), c.width(), c.height()));
                    var name = Txt.line(message(row.label()), Theme.MUTED);
                    name.horizontalSizing(Sizing.fill(100));
                    var value = Txt.line(message(row.value()), Theme.TEXT);
                    value.horizontalSizing(Sizing.fill(100));
                    cell.child(name);
                    cell.child(value);
                }
                line.child(cell);
            }
            grid.child(line);
        }
        body.child(grid);
        if (pages > 1) {
            body.child(Pager.row("facts", turned, pages, accent, to -> {
                turned = to;
                changed.run();
            }));
        }
        if (!view.peripheral().isEmpty() && columns > 2) {
            body.child(Txt.line(Theme.t("facts.peripheral", view.peripheral()), Theme.MUTED)
                    .horizontalSizing(Sizing.fill(100)));
        }
    }

    private void lights(FlowLayout body, FactsView view, boolean narrow) {
        var kind = view.kind();
        var legend = Ui.column();
        legend.gap(1);
        for (var light : Lights.values()) {
            var meaning = words(kind, "light." + light.getSerializedName());
            legend.child(narrow ? new LegendText(pos, light, meaning) : new LegendRow(pos, light, meaning));
        }
        body.child(legend);
    }

    private void redstone(FlowLayout body, FactsView view) {
        var kind = view.kind();
        if (I18n.exists("gui.trunkline.facts." + kind + ".more")) {
            body.child(Txt.wrapped(words(kind, "more"), Theme.MUTED).atMost(6));
        }
        if (view.comparator() >= 0) {
            body.child(Txt.wrapped(Theme.t("facts.comparator_now", view.comparator()), Theme.TEXT));
            body.child(Txt.wrapped(words(kind, "comparator"), Theme.MUTED).atMost(4));
        }
    }

    /** The same as a {@link LegendRow} where there is no width for one line: the meaning under the name. */
    private static final class LegendText extends BaseComponent {
        private final BlockPos pos;
        private final Lights light;
        private final Component words;

        LegendText(BlockPos pos, Lights light, Component meaning) {
            this.pos = pos;
            this.light = light;
            this.words = Component.empty().append(LightState.name(light)).append(". ").append(meaning);
            horizontalSizing(Sizing.fill(100));
            tooltip(Widget.tip(words));
        }

        @Override
        protected int determineVerticalContentSize(Sizing sizing) {
            var font = Minecraft.getInstance().font;
            int lines = font.split(words, Math.max(20, space.width() - 16)).size();
            return Math.clamp(lines, 1, 3) * 10 + 2;
        }

        @Override
        public void draw(OwoUIDrawContext context, int mouseX, int mouseY, float partialTicks, float delta) {
            boolean now = LightState.of(pos) == light;
            if (now) {
                Theme.framed(context, x, y, width, height, Theme.CARD,
                        Theme.mix(LightState.colour(light), 0xFF000000, 0.2f));
            }
            var font = Minecraft.getInstance().font;
            Theme.lamp(context, x + 4, y + 4, LightState.colour(light), light != Lights.OFF);
            var lines = font.split(words, width - 16);
            for (int i = 0; i < Math.min(3, lines.size()); i++) {
                context.drawString(font, lines.get(i), x + 13, y + 2 + i * 10, now ? Theme.TEXT : Theme.MUTED, false);
            }
        }
    }

    /** One state of the light: its lamp, its name and what it means; the present one is framed. */
    private static final class LegendRow extends BaseComponent {
        private final BlockPos pos;
        private final Lights light;
        private final Component meaning;

        LegendRow(BlockPos pos, Lights light, Component meaning) {
            this.pos = pos;
            this.light = light;
            this.meaning = meaning;
            sizing(Sizing.fill(100), Sizing.fixed(13));
            tooltip(Widget.tip(meaning));
        }

        @Override
        public void draw(OwoUIDrawContext context, int mouseX, int mouseY, float partialTicks, float delta) {
            boolean now = LightState.of(pos) == light;
            if (now) {
                Theme.framed(context, x, y, width, height, Theme.CARD,
                        Theme.mix(LightState.colour(light), 0xFF000000, 0.2f));
            }
            var font = Minecraft.getInstance().font;
            Theme.lamp(context, x + 5, y + 5, LightState.colour(light), light != Lights.OFF);
            context.drawString(font, LightState.name(light), x + 14, y + 3, now ? Theme.TEXT : Theme.MUTED, false);
            var mark = now ? Theme.t("facts.now") : Component.empty();
            int room = width - 52 - (now ? font.width(mark) + 6 : 0) - 2;
            var shown = meaning.getString();
            if (font.width(shown) > room) shown = font.plainSubstrByWidth(shown, room - font.width("...")) + "...";
            context.drawString(font, shown, x + 52, y + 3, now ? Theme.TEXT : Theme.MUTED, false);
            if (now) context.drawString(font, mark, x + width - 4 - font.width(mark), y + 3, LightState.colour(light), false);
        }
    }
}
