package dev.trunkline.client.screen;

import static dev.trunkline.client.ui.Theme.t;

import dev.trunkline.client.ui.DeviceReset;
import dev.trunkline.client.ui.Btn;
import dev.trunkline.client.ui.Dialog;
import dev.trunkline.client.ui.Icon;
import dev.trunkline.client.ui.Segmented;
import dev.trunkline.client.ui.Theme;
import dev.trunkline.client.ui.Txt;
import dev.trunkline.client.ui.Ui;
import dev.trunkline.core.addr.Cidr;
import dev.trunkline.core.addr.Ip4;
import dev.trunkline.mod.gui.screen.Health;
import dev.trunkline.mod.gui.screen.NicView;
import dev.trunkline.mod.gui.screen.ScreenAction;
import dev.trunkline.mod.gui.screen.WirelessAction;
import io.wispforest.owo.ui.container.FlowLayout;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.network.chat.Component;

/** The network interface screen: which computer uses it and which address it has. */
public final class NicGui extends NetScreen<NicView> {
    public NicGui(NicView view) {
        super(view, WirelessParts.NIC);
    }

    @Override
    protected List<Nav> nav() {
        var overview = new Nav("overview", Icon.HOME, t("page.overview"));
        if (!view.manage()) return List.of(overview);
        return List.of(overview, new Nav("settings", Icon.GEAR, t("page.settings")));
    }

    @Override
    protected Component heading() {
        return t("wl.title.nic");
    }

    @Override
    protected Icon deviceIcon() {
        return Icon.PLUG;
    }

    @Override
    protected Component help(String page) {
        return t("tip.nic." + page);
    }

    @Override
    protected void buildToolbar(String page, FlowLayout toolbar) {
        toolbar.child(titleRow(t("page." + page),
                page.equals("settings") && view.manage() ? DeviceReset.button(this, view.pos()) : null));
    }

    private static ScreenAction address(boolean manual, String address, String router, String dns) {
        return new ScreenAction.Wireless(new WirelessAction.SetAddress(manual, address, router, dns));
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
        for (var problem : view.health().problems()) {
            var key = problem.text().key();
            var help = "tip." + key.substring(key.indexOf("problem.") + "problem.".length());
            var fix = problem.fix() == Health.Fix.AUTO_ADDRESS
                    ? Ui.button("fix-auto", t("wl.nic.use_auto"), null, Btn.Style.PRIMARY, accent,
                            () -> send(address(false, "", "", "")))
                    : Ui.button("fix-show_help", t("show_me"), null, Btn.Style.PRIMARY, accent,
                            () -> openHelp(t(help)));
            body.child(Ui.problemCard(message(problem.text()), fix));
        }
        if (!view.manage()) {
            body.child(Ui.note(Icon.LOCK, t("readonly.operator"), Theme.MUTED));
            return;
        }
        var computer = view.computer() < 0 ? t("wl.nic.computer")
                : view.label().isEmpty() ? t("device.computer", view.computer()) : Component.literal(view.label());
        boolean bound = view.computer() >= 0;
        boolean running = bound && view.running();
        boolean addressed = !view.address().isEmpty();
        body.child(new Diagrams.Chain(List.of(
                new Diagrams.End(null, Icon.COMPUTER, computer,
                        !bound ? t("diagram.none") : t(running ? "device.on" : "device.off"),
                        running ? Theme.LIGHT_IDLE : Theme.LIGHT_OFF, bound),
                new Diagrams.End(() -> dev.trunkline.client.ui.LightState.item(view.pos()), Icon.PLUG,
                        t("diagram.interface"), bound ? Component.literal(view.interfaceName()) : t("this_block"), 0, true),
                new Diagrams.End(null, view.cable() ? Icon.CABLE : Icon.OFF,
                        t(view.cable() ? "diagram.network" : "diagram.no_cable"),
                        addressed ? Component.literal(view.address()) : t("device.no_address"),
                        addressed ? Theme.LIGHT_IDLE : view.cable() ? Theme.LIGHT_SETUP : Theme.LIGHT_OFF,
                        view.cable())),
                List.of(new Diagrams.Link(running ? accent : Theme.BORDER, bound, false, null),
                        new Diagrams.Link(view.cable() ? accent : Theme.BORDER, view.cable(), false, null)), accent));

        if (view.computer() < 0) {
            body.child(Ui.note(Icon.HELP, t(view.cable() ? "wl.nic.next.computer" : "wl.nic.next.both"), Theme.TEXT));
            return;
        }
        if (!view.cable()) body.child(Ui.note(Icon.HELP, t("wl.nic.next.cable"), Theme.TEXT));
        var buttons = new ArrayList<io.wispforest.owo.ui.core.Component>();
        buttons.add(Ui.button("edit-address", t("change"), Icon.PENCIL, Btn.Style.NORMAL, accent,
                this::addressDialog));
        if (view.manual()) {
            var old = address(true, view.address(), view.router(), String.join(", ", view.dns()));
            buttons.add(Ui.iconButton("remove-address", Icon.TRASH, t("wl.nic.remove"),
                    () -> confirm(t("wl.nic.remove"), t("wl.nic.remove.text", view.address()), t("remove"),
                            () -> sendUndoable(address(false, "", "", ""), old))));
        }
        body.child(WirelessParts.setting(Icon.GLOBE, accent, t(view.manual() ? "wl.nic.manual" : "wl.nic.auto"),
                view.address().isEmpty() ? t("device.no_address") : Component.literal(view.address()),
                t("wl.nic.address.tip"), buttons.toArray(io.wispforest.owo.ui.core.Component[]::new)));
        if (!view.address().isEmpty()) {
            var facts = Ui.card();
            facts.child(Ui.fact(t("wl.nic.router"),
                    view.router().isEmpty() ? t("wl.nic.none") : Component.literal(view.router())));
            facts.child(Ui.fact(t("wl.nic.dns"), view.dns().isEmpty() ? t("wl.nic.none")
                    : Component.literal(String.join(", ", view.dns()))));
            body.child(facts);
        }
    }

    // ---- the address dialog, with the same rules as the server ----

    private static Cidr parseAddress(String text) {
        try {
            var cidr = Cidr.parse(text.strip());
            int first = cidr.address().value() >>> 24;
            return cidr.prefix() >= 8 && cidr.prefix() <= 30 && cidr.isHostAddress() && first != 127 && first != 0
                    && first < 224 ? cidr : null;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static Ip4 parseIp(String text) {
        try {
            return Ip4.parse(text.strip());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static Component routerProblem(String router, String address) {
        if (router.isBlank()) return null;
        var ip = parseIp(router);
        if (ip == null) return t("invalid.ip");
        var own = parseAddress(address);
        return own == null || own.contains(ip) && !ip.equals(own.address()) ? null : t("wl.invalid.router", address);
    }

    private static Component dnsProblem(String text) {
        var parts = List.of(text.strip().split("[, ]+"));
        if (text.isBlank()) return null;
        return parts.size() <= 4 && parts.stream().allMatch(p -> parseIp(p) != null) ? null : t("invalid.dns");
    }

    private void addressDialog() {
        var mode = new int[] { view.manual() ? 1 : 0 };
        var value = new String[] { view.address(), view.router(), String.join(", ", view.dns()) };
        var dialog = new Dialog[1];
        dialog[0] = new Dialog(t("wl.nic.address"), t("save"), d -> {
            var choice = new Segmented(List.of(t("automatic"), t("manual")), mode[0], accent, next -> {
                mode[0] = next;
                d.rebuild();
            });
            choice.id("seg-address");
            d.add(choice);
            if (mode[0] == 0) {
                d.add(Txt.wrapped(t("wl.nic.auto.help"), Theme.MUTED));
                return;
            }
            d.text("address", t("field.address"), t("wl.nic.field.address.tip"), value[0], 18, v -> value[0] = v,
                    () -> parseAddress(value[0]) == null ? t("wl.invalid.address") : null);
            d.text("router", t("wl.nic.router.optional"), t("wl.nic.field.router.tip"), value[1], 15,
                    v -> value[1] = v, () -> routerProblem(value[1], value[0]));
            d.text("dns", t("wl.nic.dns.optional"), t("field.dns.tip"), value[2], 70, v -> value[2] = v,
                    () -> dnsProblem(value[2]));
        }, () -> sendDialog(dialog[0], address(mode[0] == 1, value[0], value[1], value[2])))
                .model(() -> mode[0] + String.join("|", value));
        openDialog(dialog[0]);
    }
}
