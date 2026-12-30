package dev.trunkline.client.screen;

import static dev.trunkline.client.ui.Theme.t;

import dev.trunkline.client.ui.Icon;
import dev.trunkline.client.ui.IconView;
import dev.trunkline.client.ui.Theme;
import dev.trunkline.client.ui.Txt;
import dev.trunkline.client.ui.Ui;
import dev.trunkline.mod.gui.screen.Health;
import dev.trunkline.mod.gui.services.ServiceView;
import io.wispforest.owo.ui.container.Containers;
import io.wispforest.owo.ui.container.FlowLayout;
import io.wispforest.owo.ui.core.Insets;
import io.wispforest.owo.ui.core.Sizing;
import io.wispforest.owo.ui.core.VerticalAlignment;
import java.util.List;
import net.minecraft.network.chat.Component;

/** The network analyzer's report: the path as connected icons, and the radio networks in range. */
public final class AnalyzerGui extends ServiceGui<ServiceView.Report> {
    public AnalyzerGui(ServiceView.Report view) {
        super(view, Theme.ROUTER, view.survey() ? "nearby" : "path");
    }

    /** A report names what is wrong step by step. */
    @Override
    protected net.minecraft.core.BlockPos device() {
        return null;
    }

    @Override
    boolean shows(ServiceView next) {
        return next instanceof ServiceView.Report report && report.survey() == view.survey()
                && (report.survey() || report.pos().equals(view.pos()));
    }

    static Icon icon(String kind) {
        return switch (kind) {
            case "CABLE" -> Icon.CABLE;
            case "SWITCH" -> Icon.SWITCH;
            case "ROUTER" -> Icon.ROUTER;
            case "COMPUTER" -> Icon.COMPUTER;
            case "ACCESS_POINT", "TOWER" -> Icon.WIFI;
            case "BACKBONE" -> Icon.ROUTE;
            case "PHONE" -> Icon.PHONE;
            case "REGISTRY" -> Icon.GLOBE;
            case "RACK" -> Icon.MONITOR;
            default -> Icon.OFF;
        };
    }

    @Override
    protected List<Nav> nav() {
        var nearby = new Nav("nearby", Icon.WIFI, t("page.nearby"));
        return view.survey() ? List.of(nearby) : List.of(new Nav("path", Icon.ROUTE, t("page.path")), nearby);
    }

    @Override
    public void show(String next) {
        super.show(next);
        refresh(); // The header's sentence depends on the page.
    }

    /** The red step is on the Path page only, so elsewhere the sentence says where to look. */
    @Override
    protected Component sentence() {
        if (!view.survey() && page().equals("nearby") && view.health().level() != Health.Level.ONLINE) {
            return t("analyzer.see_path");
        }
        return super.sentence();
    }

    @Override
    protected Component heading() {
        return t("analyzer.title");
    }

    /** A report is about somebody else's block: it has no Facts page of its own. */
    @Override
    protected net.minecraft.core.BlockPos factsAt() {
        return null;
    }

    @Override
    protected Icon deviceIcon() {
        return Icon.SEARCH;
    }

    @Override
    protected Component help(String page) {
        return t("tip.analyzer." + page);
    }

    @Override
    protected void buildToolbar(String page, FlowLayout toolbar) {
        toolbar.child(titleRow(t("page." + page), null));
    }

    @Override
    protected void buildBody(String page, FlowLayout body) {
        if (page.equals("nearby")) nearby(body);
        else path(body);
    }

    private static int colour(ServiceView.State state) {
        return switch (state) {
            case OK -> Theme.GOOD;
            case WARN -> Theme.WARN;
            case BROKEN -> Theme.BAD;
            case UNCHECKED -> Theme.OFF;
        };
    }

    private static Icon mark(ServiceView.State state) {
        return switch (state) {
            case OK -> Icon.CHECK;
            case WARN -> Icon.WARN;
            case BROKEN -> Icon.CLOSE;
            case UNCHECKED -> Icon.OFF;
        };
    }

    private void path(FlowLayout body) {
        var steps = view.steps();
        for (int i = 0; i < steps.size(); i++) {
            var step = steps.get(i);
            // One child per step, so that a long path is cut into screenfuls between cards.
            var entry = Containers.verticalFlow(Sizing.fill(100), Sizing.content());
            if (i > 0) {
                entry.child(new ServiceWidgets.Link(colour(step.state()), step.state() == ServiceView.State.BROKEN));
                // The line meets the card above, over the page's gap between two things.
                entry.margins(Insets.top(-Theme.GAP));
            }
            entry.child(card(step, i));
            body.child(entry);
        }
        if (!view.facts().isEmpty()) {
            var facts = Ui.card();
            for (var fact : view.facts()) facts.child(Ui.fact(words(fact.label()), capital(words(fact.value()))));
            body.child(facts);
        }
        if (!view.manage()) body.child(Ui.note(Icon.LOCK, t("analyzer.partial"), Theme.MUTED));
    }

    /** The diagnosis words its findings for the middle of a sentence; here each stands alone. */
    private static Component capital(Component text) {
        var words = text.getString();
        return words.isEmpty() ? text
                : Component.literal(Character.toUpperCase(words.charAt(0)) + words.substring(1));
    }

    private FlowLayout card(ServiceView.Step step, int index) {
        var state = step.state();
        int colour = colour(state);
        var card = Containers.horizontalFlow(Sizing.fill(100), Sizing.content());
        card.gap(Theme.GAP + 2);
        card.padding(Insets.of(4, 4, 6, 4));
        card.verticalAlignment(VerticalAlignment.TOP);
        card.surface(state == ServiceView.State.BROKEN ? Theme.framed(0xFF36202A, Theme.BAD)
                : state == ServiceView.State.WARN ? Theme.framed(0xFF332A14, Theme.shade(Theme.WARN, 0.75f))
                : Theme.panel(state == ServiceView.State.UNCHECKED ? 0xFF1A1F29 : Theme.CARD));
        card.child(new IconView(icon(step.icon()),
                state == ServiceView.State.UNCHECKED ? Theme.OFF : 0xFFFFFFFF, Theme.shade(colour, 0.4f)));
        var text = Ui.stretch();
        text.child(Txt.wrapped(words(step.title()), state == ServiceView.State.UNCHECKED ? Theme.MUTED : Theme.TEXT));
        text.child(Txt.wrapped(capital(words(step.detail())), state == ServiceView.State.BROKEN ? Theme.BAD : Theme.MUTED));
        if (!step.fix().key().isEmpty()) {
            var fix = Txt.wrapped(t("analyzer.fix", words(step.fix())), Theme.TEXT);
            fix.margins(Insets.top(3));
            text.child(fix);
        }
        card.child(text);
        var mark = new IconView(mark(state), colour);
        mark.tooltip(t("analyzer.state." + lower(state)));
        card.child(mark);
        card.id("step-" + index);
        return card;
    }

    private void nearby(FlowLayout body) {
        if (view.networks().isEmpty()) {
            body.child(Ui.emptyState(Icon.WIFI, t("survey.empty"), t("survey.empty.help"), null));
            return;
        }
        int index = 0;
        for (var network : view.networks()) {
            int bars = 1 + (int) Math.max(0, Math.min(3, (network.range() - network.distance()) * 4L
                    / Math.max(1, network.range())));
            var row = Ui.listRow(network.locked() ? Icon.LOCK : Icon.WIFI,
                    network.locked() ? Theme.MUTED : Theme.GOOD, Component.literal(network.name()),
                    NetScreen.joined(t(network.tower() ? "survey.tower" : "survey.wifi"),
                            t(network.locked() ? "survey.locked" : "survey.open"),
                            network.distance() == 1 ? t("survey.distance.one") : t("survey.distance", network.distance())),
                    Theme.MUTED, List.of(new ServiceWidgets.Signal(bars)));
            row.tooltip(t("survey.signal", bars, network.range()));
            row.id("network-" + index++);
            body.child(row);
        }
    }
}
