package dev.trunkline.client.screen;

import static dev.trunkline.client.ui.Theme.t;

import dev.trunkline.client.ui.Icon;
import dev.trunkline.client.ui.IconView;
import dev.trunkline.client.ui.Theme;
import dev.trunkline.client.ui.Toggle;
import dev.trunkline.client.ui.Txt;
import dev.trunkline.client.ui.Ui;
import dev.trunkline.mod.gui.services.ServiceAction;
import dev.trunkline.mod.gui.services.ServiceView;
import io.wispforest.owo.ui.container.FlowLayout;
import io.wispforest.owo.ui.core.Sizing;
import java.util.List;
import java.util.Locale;
import net.minecraft.network.chat.Component;

/** The server rack: on or off, what it keeps running, and how much of each limit is used. */
public final class RackGui extends ServiceGui<ServiceView.Rack> {
    public RackGui(ServiceView.Rack view) {
        super(view, Theme.RACK, "overview");
    }

    @Override
    protected List<Nav> nav() {
        var overview = new Nav("overview", Icon.HOME, t("page.overview"));
        if (!view.manage()) return List.of(overview);
        return List.of(overview, new Nav("kept", Icon.MONITOR, t("page.kept")),
                new Nav("advanced", Icon.GEAR, t("page.advanced")));
    }

    @Override
    protected String namePage() {
        return "advanced";
    }

    @Override
    protected Component heading() {
        return t("rack.title");
    }

    @Override
    protected Icon deviceIcon() {
        return Icon.MONITOR;
    }

    @Override
    protected Component help(String page) {
        return t("tip.rack." + page);
    }

    @Override
    protected void buildToolbar(String page, FlowLayout toolbar) {
        toolbar.child(titleRow(t("page." + page), null));
    }

    @Override
    protected void buildBody(String page, FlowLayout body) {
        switch (page) {
            case "kept" -> kept(body);
            case "advanced" -> advanced(body);
            default -> overview(body);
        }
    }

    private void overview(FlowLayout body) {
        for (var problem : view.health().problems()) {
            body.child(Ui.note(Icon.WARN, words(problem.text()), Theme.WARN));
        }
        var blades = new java.util.ArrayList<Icon>();
        for (var kept : view.kept()) {
            // A blade is a computer it keeps running, as on the block.
            int running = kept.kind().equals("COMPUTER") ? kept.running() : 0;
            for (int i = 0; i < running && blades.size() < 8; i++) blades.add(AnalyzerGui.icon(kept.kind()));
        }
        // With nothing to show in the blades, their place says what to put where.
        if (view.manage() && blades.isEmpty() && view.active()) {
            body.child(Ui.note(Icon.HELP, t("rack.next"), Theme.TEXT));
        } else if (view.manage()) {
            body.child(new Diagrams.Blades(blades, view.active(), accent));
        }
        var card = Ui.card();
        var row = Ui.row();
        var text = Ui.stretch();
        // The words and the switch must agree: a rack may be switched on and still not run.
        var state = view.active() ? "rack.running" : view.enabled() ? "rack.idle" : "rack.switched_off";
        text.child(Txt.wrapped(t(state), view.active() ? Theme.GOOD : view.enabled() ? Theme.WARN : Theme.MUTED));
        // It says what the rack does; of one which is not running that would not be true.
        if (view.active()) text.child(Txt.wrapped(t("rack.explain"), Theme.MUTED).atMost(2));
        row.child(text);
        // Only who may use the switch is shown one; for everyone else the words say the state.
        if (view.operator()) {
            var toggle = new Toggle(view.enabled(), accent, on -> send(new ServiceAction.SetRack(on)));
            toggle.id("rack-enabled");
            toggle.tooltip(t("rack.toggle.tip"));
            row.child(toggle);
        }
        card.child(row);
        if (!view.operator() && view.manage()) card.child(Txt.wrapped(t("rack.toggle.locked"), Theme.MUTED));
        body.child(card);
        if (!view.manage()) {
            body.child(Ui.note(Icon.LOCK, t("readonly.operator"), Theme.MUTED));
            return;
        }
        var meters = Ui.row();
        meter(meters, "interfaces", view.interfaces(), view.interfaceLimit());
        if (view.owned() >= 0) meter(meters, "owned", view.owned(), view.ownerLimit());
        if (view.operator()) meter(meters, "everyone", view.everyone(), view.serverLimit());
        body.child(meters);
    }

    private void meter(FlowLayout into, String what, int used, int limit) {
        var card = Ui.card();
        card.horizontalSizing(Sizing.expand(33));
        card.child(Txt.line(t("rack.short." + what), Theme.MUTED).horizontalSizing(Sizing.fill(100)));
        var amount = limit < 0 ? t("rack.slots.unlimited", used) : t("rack.slots.of", used, limit);
        card.child(Txt.line(amount, limit >= 0 && used >= limit ? Theme.WARN : Theme.TEXT)
                .horizontalSizing(Sizing.fill(100)));
        if (limit >= 0) {
            card.child(new ServiceWidgets.Meter(used, limit, used >= limit ? Theme.WARN : accent));
        }
        card.tooltip(t("rack.slots." + what + ".tip"));
        card.id("meter-" + what);
        into.child(card);
    }

    private void kept(FlowLayout body) {
        if (view.kept().isEmpty()) {
            body.child(Ui.emptyState(Icon.MONITOR, t("rack.kept.empty"), t("rack.kept.help"), null));
            return;
        }
        body.child(Txt.wrapped(t(view.active() ? "rack.kept.on" : "rack.kept.off"),
                view.active() ? Theme.GOOD : Theme.WARN));
        for (var kept : view.kept()) {
            var kind = kept.kind().toLowerCase(Locale.ROOT);
            var summary = kept.kind().equals("COMPUTER") ? t("rack.kept.computers", kept.running(), kept.count())
                    : t("rack.kept.count", kept.count());
            var row = Ui.listRow(AnalyzerGui.icon(kept.kind()), view.active() ? accent : Theme.OFF,
                    t("rack.kept." + kind), summary, Theme.MUTED, List.of());
            row.id("kept-" + kind);
            body.child(row);
        }
    }

    private void advanced(FlowLayout body) {
        var facts = Ui.card();
        facts.child(Ui.fact(t("fact.hardware"), Component.literal(view.deviceId())));
        facts.child(Ui.fact(t("fact.position"), Component.literal(view.pos().toShortString())));
        facts.child(Ui.fact(t("rack.ran_for"), duration(Math.max(0, view.seconds()))));
        body.child(facts);
    }
}
