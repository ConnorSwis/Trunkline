package dev.trunkline.client.screen;

import static dev.trunkline.client.ui.Theme.t;

import dev.trunkline.client.ui.DeviceReset;
import dev.trunkline.client.ui.Btn;
import dev.trunkline.client.ui.Dialog;
import dev.trunkline.client.ui.Icon;
import dev.trunkline.client.ui.Option;
import dev.trunkline.client.ui.Segmented;
import dev.trunkline.client.ui.TextInput;
import dev.trunkline.client.ui.Theme;
import dev.trunkline.client.ui.Txt;
import dev.trunkline.client.ui.Ui;
import dev.trunkline.core.router.RouterState;
import dev.trunkline.mod.block.DeviceSettings;
import dev.trunkline.mod.gui.screen.RadioView;
import dev.trunkline.mod.gui.screen.ScreenAction;
import dev.trunkline.mod.gui.screen.WirelessAction;
import io.wispforest.owo.ui.container.FlowLayout;
import io.wispforest.owo.ui.core.Sizing;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.minecraft.network.chat.Component;

/** The access point and radio tower screens: who is connected, the network's name and password, how far. */
public final class RadioGui extends NetScreen<RadioView> {
    private static final int SEARCH_OVER = 8;
    private String search = "";

    public RadioGui(RadioView view) {
        super(view, view.tower() ? WirelessParts.TOWER : WirelessParts.ACCESS_POINT);
    }

    private String kind() {
        return view.tower() ? "tower" : "ap";
    }

    @Override
    protected List<Nav> nav() {
        var overview = new Nav("overview", Icon.HOME, t("page.overview"));
        if (!view.manage()) return List.of(overview);
        return List.of(overview, new Nav("devices", Icon.MONITOR, t("page.devices")),
                new Nav("network", Icon.WIFI, t("wl.page.network." + kind())),
                new Nav("settings", Icon.GEAR, t("page.settings")));
    }

    @Override
    protected Component heading() {
        return view.name().isEmpty() ? t("wl.title." + kind()) : Component.literal(view.name());
    }

    @Override
    protected Icon deviceIcon() {
        return Icon.WIFI;
    }

    @Override
    protected Component help(String page) {
        return t("tip." + kind() + "." + page);
    }

    @Override
    protected void buildToolbar(String page, FlowLayout toolbar) {
        toolbar.child(titleRow(page.equals("network") ? t("wl.page.network." + kind()) : t("page." + page),
                page.equals("settings") && view.manage() ? DeviceReset.button(this, view.pos()) : null));
        if (page.equals("devices") && (view.clients().size() + view.blocked().size() > SEARCH_OVER
                || !search.isEmpty())) {
            var input = new TextInput("search", search, 40, t("wl.search"), value -> {
                search = value;
                refresh();
            });
            toolbar.child(input.component());
        }
    }

    @Override
    protected void buildBody(String page, FlowLayout body) {
        switch (page) {
            case "devices" -> devices(body);
            case "network" -> network(body);
            case "settings" -> settings(body);
            default -> overview(body);
        }
    }

    // ---- overview ----

    private Component security() {
        return t(view.secured() ? "wl.security.locked" : "wl.security.open");
    }

    private void overview(FlowLayout body) {
        var problems = view.health().problems();
        if (!problems.isEmpty()) {
            body.child(Ui.problemCard(message(problems.getFirst().text()), Ui.button("fix-show_help", t("show_me"),
                    null, Btn.Style.PRIMARY, accent, () -> openHelp(t("tip.radio_unwired")))));
        }
        var row = Ui.row();
        row.gap(8);
        row.verticalAlignment(io.wispforest.owo.ui.core.VerticalAlignment.TOP);
        row.child(new Diagrams.RangeMap(view.range(), view.clients().stream()
                .map(c -> new Diagrams.Dot(name(c), c.distance(), c.device())).toList(), accent,
                () -> dev.trunkline.client.ui.LightState.item(view.pos()), problems.isEmpty() ? 136 : 108));
        var side = Ui.stretch();
        side.gap(Theme.GAP);
        var network = Ui.card();
        var title = Ui.row();
        title.child(new dev.trunkline.client.ui.IconView(view.secured() ? Icon.LOCK : Icon.WIFI,
                view.secured() ? Theme.GOOD : Theme.WARN));
        var words = Ui.stretch();
        words.child(Txt.line(Component.literal(view.name()), Theme.TEXT).horizontalSizing(Sizing.fill(100)));
        words.child(Txt.line(security(), view.secured() ? Theme.GOOD : Theme.WARN)
                .horizontalSizing(Sizing.fill(100)));
        title.child(words);
        if (view.manage()) {
            title.child(Ui.iconButton("go-network", Icon.PENCIL, t("edit"), () -> show("network")));
        }
        network.child(title);
        side.child(network);
        var coverage = Ui.card();
        coverage.child(Ui.fact(t("diagram.range"), t("wl.blocks", view.range())));
        if (view.tower()) {
            coverage.child(Ui.fact(t("diagram.masts"), t("diagram.of", view.masts(), view.maxMasts())));
            coverage.child(new WirelessParts.MastMeter(view.masts(), view.maxMasts(), accent));
            coverage.tooltip(t(view.masts() >= view.maxMasts() ? "wl.masts.full" : "wl.masts.hint",
                    view.mastRange()));
        }
        side.child(coverage);
        if (view.manage()) {
            var devices = Ui.card();
            devices.child(Txt.line(t("wl.devices.count", view.clients().size(), view.blocked().size()), Theme.TEXT)
                    .horizontalSizing(Sizing.fill(100)));
            if (view.tower() && !view.linked().isEmpty()) {
                var links = Txt.line(t("diagram.linked", view.linked().size()), Theme.MUTED);
                links.horizontalSizing(Sizing.fill(100));
                var list = Component.empty();
                for (var tower : view.linked()) {
                    if (!list.getSiblings().isEmpty()) list.append("\n");
                    list.append(t("wl.towers.row", tower.distance(), t("wl.dir." + tower.direction())));
                }
                links.tooltip(dev.trunkline.client.ui.Widget.tip(list));
                devices.child(links);
            }
            devices.child(Ui.button("go-devices", t("wl.see_all"), null, Btn.Style.NORMAL, accent,
                    () -> show("devices")));
            side.child(devices);
        } else {
            side.child(Txt.wrapped(t("readonly.operator"), Theme.MUTED));
        }
        row.child(side);
        body.child(row);
    }

    // ---- devices ----

    private static Component name(RadioView.Client client) {
        if (!client.name().isEmpty()) return Component.literal(client.name());
        return client.computer() < 0 ? t("wl.device.phone") : t("device.computer", client.computer());
    }

    private boolean matches(Component name, String address) {
        var wanted = search.strip().toLowerCase(Locale.ROOT);
        return wanted.isEmpty() || name.getString().toLowerCase(Locale.ROOT).contains(wanted)
                || address.contains(wanted);
    }

    private void devices(FlowLayout body) {
        if (view.clients().isEmpty() && view.blocked().isEmpty()) {
            body.child(Ui.emptyState(Icon.MONITOR, t("wl.devices.empty"), t("wl.devices.empty.help"),
                    Ui.button("how-connect", t("wl.how_connect"), Icon.HELP, Btn.Style.PRIMARY, accent,
                            () -> openHelp(t("tip.join")))));
            return;
        }
        int shown = 0;
        body.child(Ui.heading(t("wl.connected", view.clients().size())));
        for (var client : view.clients()) {
            var name = name(client);
            if (!matches(name, client.address())) continue;
            shown++;
            var block = Ui.button("block-" + client.device(), t("block"), Icon.BLOCK, Btn.Style.NORMAL, accent,
                    () -> confirm(t("wl.block.title"), t("wl.block.text", name), t("block"),
                            () -> sendUndoable(wireless(new WirelessAction.Block(client.device())),
                                    wireless(new WirelessAction.Unblock(client.device())))));
            var row = Ui.listRow(client.computer() < 0 ? Icon.PHONE : Icon.COMPUTER, accent, name,
                    joined(client.address().isEmpty() ? t("device.no_address") : Component.literal(client.address()),
                            t("wl.blocks_away", client.distance())), Theme.MUTED, List.of(block));
            body.child(row);
        }
        if (view.clients().isEmpty()) body.child(Ui.note(Icon.HELP, t("wl.devices.none"), Theme.MUTED));
        if (!view.blocked().isEmpty()) {
            body.child(Ui.heading(t("wl.blocked", view.blocked().size())));
            for (var device : view.blocked()) {
                var name = device.name().isEmpty() ? t("device.away", device.device().substring(12))
                        : Component.literal(device.name());
                if (!matches(name, "")) continue;
                shown++;
                body.child(Ui.listRow(Icon.BLOCK, Theme.BAD, name, t("device.blocked"), Theme.BAD,
                        List.of(Ui.button("unblock-" + device.device(), t("wl.unblock"), null, Btn.Style.NORMAL,
                                accent, () -> send(wireless(new WirelessAction.Unblock(device.device())))))));
            }
        }
        if (shown == 0 && !search.isBlank()) body.child(Ui.note(Icon.SEARCH, t("wl.search.none"), Theme.MUTED));
    }

    private static ScreenAction wireless(WirelessAction action) {
        return new ScreenAction.Wireless(action);
    }

    // ---- network ----

    private void network(FlowLayout body) {
        body.child(WirelessParts.setting(Icon.WIFI, accent, t("wl.name." + kind()),
                Component.literal(view.name()), t("wl.name." + kind() + ".tip"),
                Ui.button("edit-name", t("change"), Icon.PENCIL, Btn.Style.NORMAL, accent,
                        view.tower() ? this::channelDialog : this::nameDialog)));
        body.child(WirelessParts.setting(view.secured() ? Icon.LOCK : Icon.WARN,
                view.secured() ? Theme.GOOD : Theme.WARN, t("wl.security"), security(), t("wl.security.tip"),
                Ui.button("edit-security", t("change"), Icon.PENCIL, Btn.Style.NORMAL, accent, this::securityDialog)));
        var carrier = new ArrayList<io.wispforest.owo.ui.core.Component>();
        carrier.add(Ui.button("edit-carrier", t(view.carrier().isEmpty() ? "set" : "change"), Icon.PENCIL,
                Btn.Style.NORMAL, accent, this::carrierDialog));
        if (!view.carrier().isEmpty()) {
            var old = view.carrier();
            carrier.add(Ui.iconButton("remove-carrier", Icon.TRASH, t("wl.carrier.remove"),
                    () -> confirm(t("wl.carrier.remove"), t("wl.carrier.remove.text", old), t("remove"),
                            () -> sendUndoable(wireless(new WirelessAction.SetCarrier("")),
                                    wireless(new WirelessAction.SetCarrier(old))))));
        }
        var phones = WirelessParts.setting(Icon.PHONE, accent, t("wl.carrier"),
                view.carrier().isEmpty() ? t("wl.carrier.none") : Component.literal(view.carrier()),
                t("wl.carrier.tip"), carrier.toArray(io.wispforest.owo.ui.core.Component[]::new));
        phones.child(Txt.wrapped(t(view.carrier().isEmpty() ? "wl.carrier.none.help" : "wl.carrier.set.help"),
                Theme.MUTED));
        body.child(phones);
        access(body);
    }

    // ---- access by carriers ----

    private void access(FlowLayout body) {
        var access = WirelessParts.setting(Icon.SHIELD, accent, t("business.access"),
                t(view.carriers() ? "business.access.carriers"
                        : view.secured() ? "business.access.key" : "business.access.open"), t("business.access.tip"),
                Ui.button("switch-access", t("change"), Icon.PENCIL, Btn.Style.NORMAL, accent,
                        () -> confirm(t("business.access"),
                                t(view.carriers() ? "business.access.to_key" : "business.access.to_carriers"),
                                t("change"), () -> send(new ScreenAction.SetAccess(!view.carriers())))));
        access.child(Txt.wrapped(t("business.access.help"), Theme.MUTED));
        body.child(access);
        if (!view.carriers() && view.leases().isEmpty()) return;
        body.child(Ui.heading(t("business.leases")));
        for (var lease : view.leases()) {
            boolean suspended = lease.state().equals("blocked");
            var name = Component.literal(lease.carrier());
            body.child(Ui.listRow(Icon.PHONE, lease.state().equals("active") ? Theme.GOOD : Theme.WARN, name,
                    joined(t("business.state." + lease.state()), BusinessParts.limits(lease.rate(), lease.allowance()),
                            t("business.moved", bytes(lease.moved()))),
                    Theme.MUTED, List.of(
                            Ui.button("suspend-" + lease.carrier(),
                                    t(suspended ? "business.resume" : "business.suspend"), null, Btn.Style.GHOST,
                                    accent, () -> send(new ScreenAction.ChangeLease(lease.carrier(), suspended
                                            ? ScreenAction.LeaseStep.RESUME : ScreenAction.LeaseStep.SUSPEND))),
                            Ui.iconButton("edit-" + lease.carrier(), Icon.PENCIL, t("edit"),
                                    () -> leaseDialog(lease.carrier(), lease.rate(), lease.allowance())),
                            Ui.iconButton("remove-" + lease.carrier(), Icon.TRASH, t("remove"),
                                    () -> confirm(t("business.lease.remove"),
                                            t("business.lease.remove.text", name), t("remove"),
                                            () -> send(new ScreenAction.ChangeLease(lease.carrier(),
                                                    ScreenAction.LeaseStep.REMOVE)))))));
        }
        body.child(Ui.button("add-lease", t("add"), Icon.PLUS, Btn.Style.PRIMARY, accent,
                () -> leaseDialog("", 0, -1)));
    }

    private void leaseDialog(String carrier, long rate, long allowance) {
        var value = new String[] { carrier, BusinessParts.rateText(rate), BusinessParts.dataText(allowance) };
        var dialog = new Dialog[1];
        dialog[0] = new Dialog(t("business.lease.title"), t("save"), d -> {
            if (carrier.isEmpty()) {
                d.text("carrier", t("business.field.carrier"), t("business.field.carrier.tip"), value[0], 100,
                        v -> value[0] = v, () -> value[0].isBlank() ? t("business.invalid_carrier") : null);
            } else {
                d.add(Txt.wrapped(Component.literal(carrier), Theme.TEXT));
            }
            d.text("rate", t("business.field.rate"), t("business.field.rate.tip"), value[1], 10, v -> value[1] = v,
                    () -> BusinessParts.rateProblem(value[1]));
            d.text("data", t("business.field.data"), t("business.field.data.tip"), value[2], 10, v -> value[2] = v,
                    () -> BusinessParts.dataProblem(value[2]));
        }, () -> sendDialog(dialog[0], new ScreenAction.SetLease(value[0], BusinessParts.rate(value[1]),
                BusinessParts.data(value[2])))).model(() -> String.join("\n", value));
        openDialog(dialog[0]);
    }

    private static Component channelOrNameProblem(String value) {
        if (value.isBlank()) return t("wl.invalid.name_empty");
        return nameProblem(value);
    }

    private void nameDialog() {
        var value = new String[] { view.name() };
        var dialog = new Dialog[1];
        dialog[0] = new Dialog(t("wl.name.ap"), t("save"), d -> {
            d.text("name", t("wl.name.ap"), t("wl.name.ap.tip"), value[0], RouterState.MAX_NAME,
                    v -> value[0] = v, () -> channelOrNameProblem(value[0]));
            d.add(Txt.wrapped(t("wl.name.ap.warning"), Theme.MUTED));
        }, () -> sendDialog(dialog[0], new ScreenAction.SetName(value[0]))).model(() -> value[0]);
        openDialog(dialog[0]);
    }

    private void channelDialog() {
        var options = new ArrayList<Option>();
        options.add(new Option(view.name(), t("wl.channel.current", view.name())));
        var used = new ArrayList<String>();
        used.add(view.name());
        for (var near : view.nearby()) {
            if (used.contains(near.channel())) continue;
            used.add(near.channel());
            options.add(new Option(near.channel(),
                    t(near.yours() ? "wl.channel.yours" : "wl.channel.taken", near.channel())));
        }
        int free = 0;
        for (int i = 1; i <= 20 && free < 4; i++) {
            var candidate = "channel-" + i;
            if (used.contains(candidate)) continue;
            free++;
            options.add(new Option(candidate, t("wl.channel.free", candidate)));
        }
        // A channel cannot contain a control character, so this value stands for "type one".
        var custom = "\u0001";
        options.add(new Option(custom, t("wl.channel.custom")));
        var chosen = new String[] { view.name() };
        var typed = new String[] { "" };
        var dialog = new Dialog[1];
        dialog[0] = new Dialog(t("wl.name.tower"), t("save"), d -> {
            d.field(t("wl.name.tower"), t("wl.name.tower.tip"), dropdown("dd-channel", options, chosen[0], next -> {
                chosen[0] = next;
                d.rebuild();
            }));
            if (chosen[0].equals(custom)) {
                d.text("name", t("field.name"), t("wl.name.tower.tip"), typed[0], RouterState.MAX_NAME,
                        v -> typed[0] = v, () -> channelOrNameProblem(typed[0]));
            } else {
                var near = view.nearby().stream().filter(n -> n.channel().equals(chosen[0])).findFirst().orElse(null);
                d.add(Txt.wrapped(near == null ? t("wl.channel.hint.free")
                        : t(near.yours() ? "wl.channel.hint.yours" : "wl.channel.hint.taken", near.towers(),
                                near.distance()), near != null && !near.yours() ? Theme.WARN : Theme.MUTED));
            }
        }, () -> sendDialog(dialog[0], new ScreenAction.SetName(chosen[0].equals(custom) ? typed[0] : chosen[0])))
                .model(() -> chosen[0] + typed[0]);
        openDialog(dialog[0]);
    }

    private void securityDialog() {
        var mode = new int[] { view.secured() ? 1 : 0 };
        var key = new String[] { "" };
        var shown = new boolean[1];
        var dialog = new Dialog[1];
        dialog[0] = new Dialog(t("wl.security"), t("save"), d -> {
            var choice = new Segmented(List.of(t("wl.security.choice.open"), t("wl.security.choice.password")),
                    mode[0], accent, next -> {
                        mode[0] = next;
                        d.rebuild();
                    });
            choice.id("seg-security");
            d.add(choice);
            if (mode[0] == 0) {
                d.add(Txt.wrapped(t("wl.security.open.help"), Theme.WARN));
                return;
            }
            var input = d.text("key", t(view.secured() ? "wl.security.new" : "field.password"),
                    t("wl.security.field.tip"), key[0], DeviceSettings.MAX_KEY, v -> key[0] = v,
                    () -> key[0].isEmpty() ? t("invalid.password_empty") : null);
            if (!shown[0]) {
                input.box().setFormatter((text, at) -> net.minecraft.util.FormattedCharSequence
                        .forward("*".repeat(text.length()), net.minecraft.network.chat.Style.EMPTY));
            }
            d.add(new WirelessParts.Strength(() -> key[0]));
            d.add(Ui.button("key-show", t(shown[0] ? "hide" : "show"), Icon.EYE, Btn.Style.GHOST, accent, () -> {
                shown[0] = !shown[0];
                d.rebuild();
            }));
            d.add(Txt.wrapped(t("wl.security.warning"), Theme.MUTED));
        }, () -> sendDialog(dialog[0], wireless(new WirelessAction.SetSecurity(mode[0] == 0,
                mode[0] == 0 ? "" : key[0])))).model(() -> mode[0] + key[0]);
        openDialog(dialog[0]);
    }

    private void carrierDialog() {
        var value = new String[] { view.carrier() };
        var dialog = new Dialog[1];
        dialog[0] = new Dialog(t("wl.carrier"), t("save"), d -> {
            d.add(Txt.wrapped(t("wl.carrier.tip"), Theme.MUTED));
            d.text("carrier", t("wl.carrier.field"), t("wl.carrier.tip"), value[0], 128, v -> value[0] = v,
                    () -> value[0].isBlank() || DeviceSettings.validCarrier(value[0].strip()) ? null
                            : t("wl.invalid.carrier"));
        }, () -> sendDialog(dialog[0], wireless(new WirelessAction.SetCarrier(value[0])))).model(() -> value[0]);
        openDialog(dialog[0]);
    }

    // ---- settings ----

    private void settings(FlowLayout body) {
        passwordSection(body, view.passwordSet());
        var facts = Ui.card();
        facts.child(Ui.fact(t("fact.hardware"), Component.literal(view.deviceId())));
        facts.child(Ui.fact(t("fact.position"), Component.literal(view.pos().toShortString())));
        body.child(facts);
    }
}
