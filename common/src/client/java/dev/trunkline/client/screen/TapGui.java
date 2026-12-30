package dev.trunkline.client.screen;

import static dev.trunkline.client.ui.Theme.t;

import dev.trunkline.client.ui.Btn;
import dev.trunkline.client.ui.DeviceReset;
import dev.trunkline.client.ui.Dialog;
import dev.trunkline.client.ui.Icon;
import dev.trunkline.client.ui.Segmented;
import dev.trunkline.client.ui.Theme;
import dev.trunkline.client.ui.Txt;
import dev.trunkline.client.ui.Ui;
import dev.trunkline.mod.gui.screen.ScreenAction;
import dev.trunkline.mod.gui.screen.TapView;
import io.wispforest.owo.ui.container.FlowLayout;
import io.wispforest.owo.ui.core.Sizing;
import java.util.List;
import net.minecraft.network.chat.Component;

/** The Cable Tap screen: whether it copies, what it lets through its filter, and how much it has copied. */
public final class TapGui extends NetScreen<TapView> {
    public TapGui(TapView view) {
        super(view, Theme.TAP);
    }

    @Override
    protected List<Nav> nav() {
        var overview = new Nav("overview", Icon.HOME, t("page.overview"));
        if (!view.manage()) return List.of(overview);
        return List.of(overview, new Nav("settings", Icon.GEAR, t("page.settings")));
    }

    /** The name has its own control here. */
    @Override
    protected String namePage() {
        return null;
    }

    @Override
    protected Component heading() {
        return view.name().isEmpty() ? t("tap.title") : Component.literal(view.name());
    }

    @Override
    protected Icon deviceIcon() {
        return Icon.EYE;
    }

    @Override
    protected Component help(String page) {
        return t("tip.tap." + page);
    }

    @Override
    protected void buildToolbar(String page, FlowLayout toolbar) {
        toolbar.child(titleRow(t("page." + page),
                page.equals("settings") && view.manage() ? DeviceReset.button(this, view.pos()) : null));
    }

    private Component filter() {
        if (view.proto().isEmpty() && view.host().isEmpty() && view.port() == 0) return t("tap.filter.all");
        return joined(view.proto().isEmpty() ? t("tap.filter.any_proto") : Component.literal(view.proto().toUpperCase()),
                view.host().isEmpty() ? t("tap.filter.any_host") : Component.literal(view.host()),
                view.port() == 0 ? t("tap.filter.any_port") : t("tap.filter.port", view.port()));
    }

    private static FlowLayout counter(Component name, long value, int colour) {
        var card = Ui.card();
        card.horizontalSizing(Sizing.expand(25));
        card.child(Txt.line(Component.literal(String.valueOf(value)), colour).centred()
                .horizontalSizing(Sizing.fill(100)));
        card.child(Txt.line(name, Theme.MUTED).centred().horizontalSizing(Sizing.fill(100)));
        return card;
    }

    @Override
    protected void buildBody(String page, FlowLayout body) {
        if (page.equals("settings")) {
            nameCard(body, "rename", view.name(), () -> nameDialog("device_name", view.name()));
            passwordSection(body, view.passwordSet());
            var facts = Ui.card();
            facts.child(Ui.fact(t("fact.hardware"), Component.literal(view.deviceId())));
            facts.child(Ui.fact(t("fact.position"), Component.literal(view.pos().toShortString())));
            body.child(facts);
            return;
        }
        if (!view.enabled()) {
            body.child(Ui.note(Icon.OFF, t("tap.disabled"), Theme.OFF));
            return;
        }
        body.child(new Diagrams.Chain(List.of(
                new Diagrams.End(null, Icon.CABLE, t("tap.cable"), t("tap.passing"), 0, true),
                new Diagrams.End(() -> dev.trunkline.client.ui.LightState.item(view.pos()), Icon.EYE, t("tap.title"),
                        t(view.running() ? "tap.copying" : "tap.stopped"),
                        view.running() ? Theme.LIGHT_IDLE : Theme.LIGHT_OFF, true),
                new Diagrams.End(null, Icon.COMPUTER, t("tap.program"), t("tap.queued", view.queued()), 0, true)),
                List.of(new Diagrams.Link(accent, true, view.running(), null),
                        new Diagrams.Link(view.running() ? accent : Theme.BORDER, view.running(), false, null)),
                accent));
        if (!view.manage()) {
            body.child(Ui.note(Icon.LOCK, t("readonly.operator"), Theme.MUTED));
            return;
        }
        var counters = Ui.row();
        counters.child(counter(t("tap.seen"), view.seen(), Theme.TEXT));
        counters.child(counter(t("tap.copied"), view.copied(), Theme.GOOD));
        counters.child(counter(t("tap.dropped"), view.dropped(), view.dropped() > 0 ? Theme.WARN : Theme.MUTED));
        counters.child(counter(t("tap.waiting"), view.queued(), Theme.TEXT));
        body.child(counters);
        var card = Ui.card();
        card.child(Ui.fact(t("tap.filter"), filter()));
        var buttons = Ui.row();
        buttons.child(view.running()
                ? Ui.button("tap-stop", t("tap.stop"), Icon.OFF, Btn.Style.NORMAL, accent,
                        () -> send(new ScreenAction.TapStop()))
                : Ui.button("tap-start", t("tap.start"), Icon.CHECK, Btn.Style.PRIMARY, accent,
                        () -> send(new ScreenAction.TapStart(view.proto(), view.host(), view.port()))));
        buttons.child(Ui.button("tap-filter", t("tap.filter.change"), Icon.PENCIL, Btn.Style.NORMAL, accent,
                this::filterDialog));
        card.child(buttons);
        body.child(card);
        body.child(Txt.wrapped(t("tap.tls"), Theme.MUTED).atMost(2));
    }

    private void filterDialog() {
        var protos = List.of("", "tcp", "udp");
        var proto = new int[] { Math.max(0, protos.indexOf(view.proto())) };
        var value = new String[] { view.host(), view.port() == 0 ? "" : String.valueOf(view.port()) };
        var dialog = new Dialog[1];
        dialog[0] = new Dialog(t("tap.filter"), t("tap.filter.apply"), d -> {
            var choice = new Segmented(List.of(t("tap.filter.any_proto"), Component.literal("TCP"),
                    Component.literal("UDP")), proto[0], accent, next -> {
                        proto[0] = next;
                        d.rebuild();
                    });
            choice.id("seg-proto");
            d.add(choice);
            d.text("host", t("tap.filter.host"), t("tap.filter.host.tip"), value[0], 64, v -> value[0] = v,
                    () -> null);
            d.text("port", t("tap.filter.port_field"), t("tap.filter.port_field.tip"), value[1], 5,
                    v -> value[1] = v, () -> value[1].isBlank() || value[1].strip().matches("[0-9]{1,5}")
                            && Integer.parseInt(value[1].strip()) <= 65535 ? null : t("tap.filter.bad_port"));
        }, () -> sendDialog(dialog[0], new ScreenAction.TapStart(protos.get(proto[0]), value[0].strip(),
                value[1].isBlank() ? 0 : Integer.parseInt(value[1].strip())))).model(() -> proto[0] + value[0] + value[1]);
        openDialog(dialog[0]);
    }
}
