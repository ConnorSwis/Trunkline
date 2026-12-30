package dev.trunkline.client.screen;

import static dev.trunkline.client.ui.Theme.t;

import dev.trunkline.client.ui.DeviceReset;
import dev.trunkline.client.ui.Btn;
import dev.trunkline.client.ui.Icon;
import dev.trunkline.client.ui.Theme;
import dev.trunkline.client.ui.Txt;
import dev.trunkline.client.ui.Ui;
import dev.trunkline.mod.gui.screen.BackboneView;
import dev.trunkline.mod.gui.screen.ScreenAction;
import dev.trunkline.mod.gui.screen.WirelessAction;
import io.wispforest.owo.ui.container.FlowLayout;
import io.wispforest.owo.ui.core.Sizing;
import java.util.Comparator;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;

/** The backbone terminal screen: whether the link works, and how to make or end it. */
public final class BackboneGui extends NetScreen<BackboneView> {
    private dev.trunkline.client.ui.FactsPage speeds;

    public BackboneGui(BackboneView view) {
        super(view, WirelessParts.BACKBONE);
    }

    @Override
    public void tick() {
        super.tick();
        if (!page().equals("overview")) return;
        if (speeds == null) {
            speeds = new dev.trunkline.client.ui.FactsPage(view.pos(), accent, this::refresh);
            speeds.open();
        }
        speeds.tick();
    }

    @Override
    protected List<Nav> nav() {
        var overview = new Nav("overview", Icon.HOME, t("page.overview"));
        if (!view.manage()) return List.of(overview);
        return List.of(overview, new Nav("settings", Icon.GEAR, t("page.settings")));
    }

    @Override
    protected Component heading() {
        return t("wl.title.backbone");
    }

    @Override
    protected Icon deviceIcon() {
        return Icon.GLOBE;
    }

    @Override
    protected Component help(String page) {
        return t("tip.backbone." + page);
    }

    @Override
    protected void buildToolbar(String page, FlowLayout toolbar) {
        toolbar.child(titleRow(t("page." + page),
                page.equals("settings") && view.manage() ? DeviceReset.button(this, view.pos()) : null));
    }

    @Override
    protected void buildBody(String page, FlowLayout body) {
        if (page.equals("settings")) {
            passwordSection(body, view.passwordSet());
            var facts = Ui.card();
            facts.child(Ui.fact(t("fact.hardware"), Component.literal(view.deviceId())));
            facts.child(Ui.fact(t("fact.position"), Component.literal(view.pos().toShortString())));
            body.child(facts);
            return;
        }
        if (!view.enabled()) {
            body.child(Ui.note(Icon.OFF, t("wl.backbone.disabled"), Theme.OFF));
            return;
        }
        if (!view.paired()) body.child(Txt.wrapped(t("wl.backbone.purpose"), Theme.MUTED).atMost(2));
        body.child(chain());
        if (!view.manage()) {
            body.child(Ui.note(Icon.LOCK, t("readonly.operator"), Theme.MUTED));
            return;
        }
        if (view.paired()) linked(body);
        else howTo(body);
    }

    private Diagrams.Chain chain() {
        boolean linked = view.paired();
        boolean up = linked && view.partnerPresent();
        int colour = up ? Theme.LIGHT_IDLE : linked ? Theme.LIGHT_BUSY : Theme.BORDER;
        var speed = up ? dev.trunkline.client.ui.FactsPage.figure(view.pos(), "gui.trunkline.facts.n.link_rate") : null;
        return new Diagrams.Chain(List.of(
                new Diagrams.End(() -> dev.trunkline.client.ui.LightState.item(view.pos()), Icon.GLOBE,
                        t("this_block"), where(view.pos()), 0, true),
                new Diagrams.End(linked ? () -> new net.minecraft.world.item.ItemStack(
                        dev.trunkline.mod.ModContent.BACKBONE_TERMINAL) : null, Icon.OFF,
                        t(linked ? "wl.backbone.partner" : "wl.backbone.nobody"),
                        linked ? where(view.partner()) : t("wl.backbone.none"), linked ? colour : 0, linked)),
                List.of(new Diagrams.Link(colour, up, up, speed != null ? speed
                        : t(up ? "wl.backbone.up" : linked ? "wl.backbone.broken" : "wl.backbone.none"))), accent);
    }

    private static Component where(BlockPos pos) {
        return t("wl.at", pos.getX(), pos.getY(), pos.getZ());
    }

    private static ScreenAction wireless(WirelessAction action) {
        return new ScreenAction.Wireless(action);
    }

    private void linked(FlowLayout body) {
        var partner = view.others().stream()
                .filter(o -> o.pos().equals(view.partner()) && o.dimension().equals(view.partnerDimension()))
                .findFirst().orElse(null);
        var card = Ui.card();
        card.child(Txt.line(t("wl.backbone.linked_to"), Theme.MUTED).horizontalSizing(Sizing.fill(100)));
        card.child(Txt.line(joined(where(view.partner()), Component.literal(view.partnerDimension())), Theme.TEXT)
                .horizontalSizing(Sizing.fill(100)));
        if (partner != null && partner.distance() >= 0) {
            card.child(Txt.line(t("wl.blocks_away", partner.distance()), Theme.MUTED)
                    .horizontalSizing(Sizing.fill(100)));
        }
        if (!view.partnerPresent()) card.child(Txt.wrapped(t("wl.backbone.lost.help"), Theme.WARN));
        var buttons = Ui.row();
        buttons.child(Ui.button("unpair", t("wl.backbone.unpair"), Icon.TRASH, Btn.Style.DANGER, accent,
                () -> confirm(t("wl.backbone.unpair"), t("wl.backbone.unpair.text"), t("wl.backbone.unpair"), () -> {
                    var off = wireless(new WirelessAction.Unpair());
                    if (partner == null) send(off);
                    else sendUndoable(off, wireless(new WirelessAction.Pair(partner.key())));
                })));
        card.child(buttons);
        body.child(card);
    }

    private void howTo(FlowLayout body) {
        body.child(Ui.heading(t("wl.backbone.howto")));
        var selected = view.selected();
        boolean first = selected != BackboneView.Selected.NONE;
        body.child(WirelessParts.step(1, t("wl.backbone.step1"), view.analyzer(), !view.analyzer(), accent));
        body.child(WirelessParts.step(2, t(selected == BackboneView.Selected.OTHER ? "wl.backbone.step2.other"
                : "wl.backbone.step2"), first, view.analyzer() && !first, accent));
        body.child(WirelessParts.step(3, t(selected == BackboneView.Selected.OTHER ? "wl.backbone.step3.here"
                : "wl.backbone.step3"), false, first, accent));
        body.child(Ui.heading(t("wl.backbone.from_here")));
        if (view.others().isEmpty()) {
            body.child(Ui.note(Icon.HELP, t("wl.backbone.no_others"), Theme.MUTED));
        }
        // Free terminals first: connecting to one of those breaks nothing.
        var others = view.others().stream().sorted(Comparator.comparing(BackboneView.Other::paired)).toList();
        for (var other : others) {
            Runnable connect = () -> send(wireless(new WirelessAction.Pair(other.key())));
            var to = other.linkedTo();
            var button = Ui.button("connect-" + other.key(),
                    t(other.paired() ? "wl.backbone.move" : "wl.backbone.connect"), null,
                    other.paired() ? Btn.Style.NORMAL : Btn.Style.PRIMARY, accent,
                    () -> {
                        if (!other.paired()) connect.run();
                        else confirm(t("wl.backbone.move.title"),
                                t("wl.backbone.move.text", to.getX(), to.getY(), to.getZ()),
                                t("wl.backbone.move"), connect);
                    });
            var far = other.distance() < 0 ? Component.literal(other.dimension())
                    : t("wl.blocks_away", other.distance());
            var row = Ui.card();
            row.child(Ui.listRow(Icon.GLOBE, other.paired() ? Theme.OFF : accent, where(other.pos()), far,
                    Theme.MUTED, List.of(button)));
            if (other.paired()) {
                row.child(Txt.wrapped(t("wl.backbone.busy", to.getX(), to.getY(), to.getZ()), Theme.WARN));
            }
            body.child(row);
        }
    }
}
