package dev.trunkline.client.screen;

import static dev.trunkline.client.ui.Theme.t;

import dev.trunkline.client.Controls;
import dev.trunkline.client.ui.DeviceReset;
import dev.trunkline.client.ui.Bar;
import dev.trunkline.client.ui.Btn;
import dev.trunkline.client.ui.Dialog;
import dev.trunkline.client.ui.Graph;
import dev.trunkline.client.ui.Icon;
import dev.trunkline.client.ui.IconView;
import dev.trunkline.client.ui.Option;
import dev.trunkline.client.ui.Segmented;
import dev.trunkline.client.ui.Slider;
import dev.trunkline.client.ui.Stepper;
import dev.trunkline.client.ui.TextInput;
import dev.trunkline.client.ui.Tabs;
import dev.trunkline.client.ui.Theme;
import dev.trunkline.client.ui.Toggle;
import dev.trunkline.client.ui.Txt;
import dev.trunkline.client.ui.Ui;
import dev.trunkline.core.addr.Cidr;
import dev.trunkline.core.addr.Ip4;
import dev.trunkline.mod.gui.ControlPackets;
import dev.trunkline.mod.gui.screen.Attached;
import dev.trunkline.mod.gui.screen.DeviceRow;
import dev.trunkline.mod.gui.screen.Health;
import dev.trunkline.mod.gui.screen.LeaseRange;
import dev.trunkline.mod.gui.screen.RouterView;
import dev.trunkline.mod.gui.screen.RouterView.Port;
import dev.trunkline.mod.gui.screen.RouterView.RuleRow;
import dev.trunkline.mod.gui.screen.ScreenAction;
import io.wispforest.owo.ui.container.FlowLayout;
import io.wispforest.owo.ui.core.Sizing;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import net.minecraft.core.Direction;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;

/** The router screen: overview, ports, devices, rules, routes, traffic and settings. */
public final class RouterGui extends NetScreen<RouterView> {
    private static final int SEARCH_OVER = 8;

    private String search = "";
    private boolean showAutoRoutes;
    private boolean showAdvanced;
    private final Rate[] rates = new Rate[6];
    private int ticks;

    public RouterGui(RouterView view) {
        super(view, Theme.ROUTER);
        for (int i = 0; i < rates.length; i++) rates[i] = new Rate();
    }

    /** The bytes a port moved, sampled twice a second while the screen is open. */
    private static final class Rate {
        long lastIn = -1, lastOut = -1;
        final ArrayDeque<long[]> samples = new ArrayDeque<>();

        void sample(long in, long out) {
            if (lastIn >= 0) {
                samples.add(new long[] { Math.max(0, in - lastIn) * 2, Math.max(0, out - lastOut) * 2 });
                if (samples.size() > Graph.SAMPLES) samples.removeFirst();
            }
            lastIn = in;
            lastOut = out;
        }

        long[][] series() {
            return new long[][] { samples.stream().mapToLong(s -> s[0]).toArray(),
                    samples.stream().mapToLong(s -> s[1]).toArray() };
        }

        long[] now() {
            var last = samples.peekLast();
            return last == null ? new long[2] : last;
        }
    }

    @Override
    public void tick() {
        super.tick();
        if (ticks++ % 10 != 0) return;
        for (var port : view.ports()) rates[port.side()].sample(port.rxBytes(), port.txBytes());
        // The rates move with the clock, not only with the view.
        if (page().equals("traffic")) updateLive();
    }

    // ---- shell ----

    /** Whether the player has the home password of a managed router only: the home side and nothing else. */
    private boolean homeOnly() {
        return Controls.of(view.pos()).homeOnly();
    }

    @Override
    protected net.minecraft.core.BlockPos factsAt() {
        return homeOnly() ? null : super.factsAt();
    }

    @Override
    protected List<Nav> nav() {
        var overview = new Nav("overview", Icon.HOME, t("page.overview"));
        if (!view.manage()) return List.of(overview);
        if (homeOnly()) {
            return List.of(overview, new Nav("internet", Icon.GLOBE, t("page.internet")),
                    new Nav("devices", Icon.MONITOR, t("page.devices")), new Nav("access", Icon.LOCK, t("page.access")),
                    new Nav("ports", Icon.PLUG, t("page.ports")).apart(), new Nav("rules", Icon.SHIELD, t("page.rules")));
        }
        // Everyday pages first; what a network engineer sets up is below the line.
        return List.of(overview, new Nav("internet", Icon.GLOBE, t("page.internet")),
                new Nav("computers", Icon.COMPUTER, t("page.computers")),
                new Nav("devices", Icon.MONITOR, t("page.devices")), new Nav("access", Icon.LOCK, t("page.access")),
                new Nav("settings", Icon.GEAR, t("page.settings")),
                new Nav("ports", Icon.PLUG, t("page.ports")).apart(), new Nav("rules", Icon.SHIELD, t("page.rules")),
                new Nav("routes", Icon.ROUTE, t("page.routes")), new Nav("customers", Icon.GLOBE, t("page.customers")),
                new Nav("traffic", Icon.GRAPH, t("page.traffic")));
    }

    /** The name has its own control here. */
    @Override
    protected String namePage() {
        return null;
    }

    @Override
    protected Component heading() {
        return view.name().isEmpty() ? t("router.title") : Component.literal(view.name());
    }

    @Override
    protected Icon deviceIcon() {
        return Icon.ROUTER;
    }

    @Override
    protected Component help(String page) {
        return t("tip.router." + page);
    }

    @Override
    protected void buildToolbar(String page, FlowLayout toolbar) {
        Btn add = switch (page) {
            case "rules" -> add("add-rule", () -> ruleDialog(-1, null));
            case "routes" -> home() ? null : add("add-route", () -> routeDialog(null));
            case "customers" -> add("add-customer", () -> customerDialog(null));
            case "settings" -> view.manage() ? DeviceReset.button(this, view.pos()) : null;
            case "internet" -> view.internet().role().equals("home") ? add("add-forward", this::forwardDialog) : null;
            default -> null;
        };
        toolbar.child(titleRow(t("page." + page), add));
        if (page.equals("devices") && (view.devices().size() > SEARCH_OVER || !search.isEmpty())) {
            var row = Ui.row();
            row.child(new IconView(Icon.SEARCH, Theme.MUTED));
            var input = new TextInput("search", search, 32, t("search"), value -> {
                search = value;
                refresh();
            });
            var room = Ui.stretch();
            room.child(input.component());
            row.child(room);
            toolbar.child(row);
        }
    }

    private Btn add(String id, Runnable action) {
        return Ui.button(id, t("add"), Icon.PLUS, Btn.Style.PRIMARY, accent, action);
    }

    @Override
    protected void buildBody(String page, FlowLayout body) {
        switch (page) {
            case "internet" -> internet(body);
            case "computers" -> computers(body);
            case "ports" -> ports(body);
            case "devices" -> devices(body);
            case "rules" -> rules(body);
            case "routes" -> routes(body);
            case "customers" -> customers(body);
            case "traffic" -> traffic(body);
            case "settings" -> settings(body);
            case "access" -> access(body);
            default -> overview(body);
        }
    }

    // ---- access ----

    private void access(FlowLayout body) {
        AccessPage.build(this, body, accent, view.approval(), view.waiting(), view.approved(), view.passwordSet(),
                homeOnly());
        var control = Controls.of(view.pos());
        if (homeOnly()) {
            body.child(homePasswordCard());
        } else if (home()) {
            body.child(managedCard(control));
            if (control.managed()) body.child(homePasswordCard());
        }
    }

    private FlowLayout managedCard(ControlPackets.Control control) {
        var card = Ui.card();
        var row = Ui.row();
        var words = Ui.stretch();
        words.child(Txt.wrapped(t("managed.title"), Theme.TEXT).atMost(2));
        words.child(Txt.wrapped(t(control.managed() ? "managed.on" : "managed.off"), Theme.MUTED).atMost(3));
        row.child(words);
        var toggle = new Toggle(control.managed(), accent, on -> {
            if (!on) {
                send(new ScreenAction.SetManaged(false, ""));
            } else {
                // The toggle shows the truth again if the dialog is closed.
                refresh();
                passwordDialog("managed.password", "managed.password.help",
                        password -> new ScreenAction.SetManaged(true, password));
            }
        });
        toggle.id("managed");
        toggle.enabled(control.owner());
        toggle.tooltip(t("managed.tip"));
        row.child(toggle);
        card.child(row);
        return card;
    }

    private FlowLayout homePasswordCard() {
        var card = Ui.card();
        var row = Ui.row();
        var words = Ui.stretch();
        words.child(Txt.wrapped(t("home.password"), Theme.TEXT).atMost(2));
        words.child(Txt.wrapped(t("home.password.help"), Theme.MUTED).atMost(3));
        row.child(words);
        row.child(Ui.button("home-password", t("change"), Icon.LOCK, Btn.Style.NORMAL, accent,
                () -> passwordDialog("home.password", "home.password.help", ScreenAction.SetHomePassword::new)));
        if (homeOnly()) {
            row.child(Ui.button("lock-now", t("locked.lock_now"), Icon.LOCK, Btn.Style.GHOST, accent,
                    () -> send(new ScreenAction.LockNow())));
        }
        card.child(row);
        return card;
    }

    // ---- overview ----

    private Component portName(Port port) {
        return port.name().isEmpty() ? sideName(port.side()) : Component.literal(port.name());
    }

    private Component portName(int side) {
        return side < 0 || side >= view.ports().size() ? Component.empty() : portName(view.ports().get(side));
    }

    private static String brief(long bytes) {
        if (bytes < 1000) return bytes + "B";
        if (bytes < 1_000_000) return String.format(Locale.ROOT, "%.1fk", bytes / 1000.0);
        return String.format(Locale.ROOT, "%.1fM", bytes / 1_000_000.0);
    }

    private void overview(FlowLayout body) {
        var problems = view.health().problems();
        if (!problems.isEmpty()) {
            // One at a time, so that the drawing under it stays on the screen.
            var problem = problems.getFirst();
            var words = problems.size() == 1 ? message(problem.text())
                    : joined(message(problem.text()), t("more_problems", problems.size() - 1));
            if (!view.manage() || problem.fix() == Health.Fix.NONE) {
                body.child(Ui.note(Icon.WARN, words, Theme.WARN));
            } else {
                var show = problem.fix() == Health.Fix.SHOW_HELP || problem.fix() == Health.Fix.SHOW_PORTS;
                body.child(Ui.problemCard(words, Ui.button(
                        "fix-" + problem.fix().name().toLowerCase(Locale.ROOT), t(show ? "show_me" : "fix"), null,
                        Btn.Style.PRIMARY, accent, () -> fix(problem))));
            }
        }
        var cards = new SideCard[6];
        for (var port : view.ports()) {
            Component line = !port.enabled() ? t("port.off")
                    : port.devices() > 0 && !homeSide(port) ? count("computers", port.devices())
                    : attachedName(port.attached());
            int side = port.side();
            cards[side] = new SideCard(attachedIcon(port.attached()), portName(port), line,
                    port.linked() && port.enabled(), accent,
                    view.manage() && !(homeOnly() && side == view.internet().wanSide()) ? () -> portDialog(side)
                            : null);
            if (view.manage()) {
                cards[side].rate(() -> {
                    var now = rates[side].now();
                    return now[0] + now[1] == 0 ? null
                            : Component.literal("\u2193" + brief(now[0]) + " \u2191" + brief(now[1]));
                });
            }
            cards[side].id("side-" + side);
            // A named port also says which side it is.
            if (!port.name().isEmpty()) {
                cards[side].tooltip(joined(portName(port), sideName(side), line));
            }
        }
        if (view.manage() && !view.waiting().isEmpty()) {
            body.child(Ui.hint(Icon.LOCK, t("access.asking", view.waiting().size()), Ui.button("go-access",
                    t("show_me"), null, Btn.Style.PRIMARY, accent, () -> show("access"))));
        }
        var map = surroundings(cards, Icon.ROUTER, t("router.title"), accent, view.pos());
        var control = Controls.of(view.pos());
        if (control.managed()) {
            body.child(Ui.note(Icon.LOCK, t("managed.by", control.manager()), Theme.MUTED));
        }
        body.child(map);
        var card = Ui.card();
        if (!view.tier().isEmpty()) card.child(Ui.fact(t("tier.name"), t("tier." + view.tier())));
        if (!view.manage()) {
            card.child(Txt.wrapped(view.owner().isEmpty() ? t("readonly.operator")
                    : t("readonly.owner", view.owner()), Theme.MUTED));
        } else if (!homeOnly()) {
            card.child(Ui.fact(t("reach.networks"), view.otherNetworks() == 0 ? t("reach.none")
                    : Component.literal(String.valueOf(view.otherNetworks()))));
            if (view.namesReachable()) {
                card.child(Ui.fact(t("reach.names"), t("reach.names.yes")));
            } else {
                var row = Ui.row();
                var words = Ui.stretch();
                words.child(Txt.line(t("reach.names.hint"), Theme.MUTED).horizontalSizing(Sizing.fill(100)));
                row.child(words);
                row.child(Ui.button("names-help", t("show_me"), null, Btn.Style.NORMAL, accent,
                        () -> openHelp(t("reach.names.help"))));
                card.child(row);
            }
        }
        body.child(card);
    }

    private static Component count(String what, long n) {
        return t("count." + what + (n == 1 ? ".one" : ".many"), n);
    }

    private void fix(Health.Problem problem) {
        switch (problem.fix()) {
            case SHOW_HELP -> openHelp(t("tip.connect"));
            case SHOW_PORTS -> show("ports");
            case ENABLE_ALL -> send(new ScreenAction.EnableAll());
            case ENABLE_PORT, AUTO_ADDRESS, DHCP_ON -> {
                var p = view.ports().get(problem.port());
                boolean auto = p.auto() || problem.fix() == Health.Fix.AUTO_ADDRESS;
                boolean reset = problem.fix() == Health.Fix.AUTO_ADDRESS;
                send(new ScreenAction.SavePort(p.side(), p.name(), true, auto, reset ? "" : p.address(),
                        p.dhcp() || problem.fix() == Health.Fix.DHCP_ON, reset ? "" : p.first(), reset ? "" : p.last(),
                        p.dns()));
            }
        }
    }

    // ---- ports ----

    private boolean home() {
        return view.internet().role().equals("home");
    }

    /**
     * A side of a home router's one network. The server counts that network's computers on its first side whichever
     * side they hang on, so no side shows a count of its own; the header has the total.
     */
    private boolean homeSide(Port port) {
        return home() && port.side() != view.internet().wanSide();
    }

    private void ports(FlowLayout body) {
        // Sides with something on them first.
        for (var port : view.ports().stream().sorted(java.util.Comparator.comparing((Port p) -> !p.linked())).toList()) {
            if (homeOnly() && port.side() == view.internet().wanSide()) continue;
            Component summary;
            int colour = Theme.MUTED;
            if (!port.enabled()) {
                summary = t("port.off");
            } else if (!port.linked()) {
                summary = t("port.unconnected");
            } else {
                summary = joined(Component.literal(port.address().isEmpty() ? "-" : port.address()),
                        t(port.auto() ? "automatic" : "manual"),
                        homeSide(port) ? t("port.home") : count("computers", port.devices()));
                colour = Theme.GOOD;
            }
            var name = port.name().isEmpty() ? sideName(port.side())
                    : Component.literal(port.name()).append(" (").append(sideName(port.side())).append(")");
            body.child(Ui.listRow(attachedIcon(port.attached()), port.linked() ? accent : Theme.OFF, name, summary,
                    colour, List.of(Ui.button("edit-port-" + port.side(), t("edit"), null, Btn.Style.NORMAL, accent,
                            () -> portDialog(port.side())))));
        }
    }

    private void resetPort(Port p) {
        sendUndoable(new ScreenAction.ResetPort(p.side()), new ScreenAction.SavePort(p.side(), p.name(), p.enabled(),
                p.auto(), p.auto() ? "" : p.address(), p.dhcp(), p.first(), p.last(), p.dns()));
    }

    /** The form of one port. */
    private static final class PortForm {
        String name, address, first, last, dns;
        boolean enabled, auto, dhcp, customRange, customDns;
        /** The network the range section was last built for. */
        String rangeSubnet = "";

        PortForm(Port p) {
            name = p.name();
            enabled = p.enabled();
            auto = p.auto();
            address = p.address();
            dhcp = p.dhcp();
            customRange = !p.first().isEmpty();
            first = customRange ? p.first() : p.defaultFirst();
            last = customRange ? p.last() : p.defaultLast();
            customDns = !p.dns().isEmpty();
            dns = String.join(", ", p.dns());
        }

        List<String> servers() {
            return Arrays.stream(dns.split("[, ]+")).filter(s -> !s.isEmpty()).toList();
        }

        Object snapshot() {
            return Arrays.asList(name, enabled, auto, auto ? "" : address, dhcp, customRange,
                    customRange ? first + "-" + last : "", customDns, customDns ? dns : "");
        }
    }

    private static Cidr cidrOrNull(String text) {
        try {
            var out = Cidr.parse(text.strip());
            return out.prefix() < 8 || out.prefix() > 30 || !out.isHostAddress() ? null : out;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static Ip4 ipOrNull(String text) {
        try {
            return Ip4.parse(text.strip());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /** The port dialog is in four parts, so that none of them needs scrolling on a small screen. */
    private static final List<String> PORT_TABS = List.of("port.tab.port", "port.tab.address", "port.tab.devices",
            "port.tab.dns");

    private void portDialog(int side) {
        var port = view.ports().get(side);
        var form = new PortForm(port);
        var tab = new int[1];
        var dialog = new Dialog[1];
        dialog[0] = new Dialog(t("port.title", sideName(side)), t("save"), d -> {
            d.add(dialogTabs(d, tab, PORT_TABS));
            var subnet = form.auto ? port.auto() ? cidrOrNull(port.address()) : null : cidrOrNull(form.address);
            if (subnet != null && !subnet.canonical().toString().equals(form.rangeSubnet)) {
                form.rangeSubnet = subnet.canonical().toString();
                if (form.customRange) refit(form, subnet);
            }
            switch (tab[0]) {
                case 0 -> portBasics(d, form, port, side);
                case 1 -> portAddress(d, form, port);
                case 2 -> portDevices(d, form, subnet);
                default -> portDns(d, form);
            }
            // What is wrong on a part which does not show keeps Save off too, and says where to look.
            d.require(() -> {
                int wrong = portProblem(form, port);
                return wrong < 0 || wrong == tab[0] ? null : t("invalid.see_tab", t(PORT_TABS.get(wrong)));
            });
        }, () -> {
            boolean range = form.dhcp && form.customRange;
            sendDialog(dialog[0], new ScreenAction.SavePort(side, form.name, form.enabled, form.auto,
                    form.auto ? "" : form.address.strip(), form.dhcp, range ? form.first.strip() : "",
                    range ? form.last.strip() : "", form.customDns ? form.servers() : List.of()));
        }).model(form::snapshot);
        openDialog(dialog[0]);
    }

    private Tabs dialogTabs(Dialog d, int[] tab, List<String> keys) {
        var out = new Tabs(keys.stream().map(key -> (Component) t(key)).toList(), tab[0], accent, next -> {
            tab[0] = next;
            d.rebuild();
        });
        out.id("dialog-tabs");
        return out;
    }

    /** The first part of the port dialog whose fields cannot be saved, or -1. */
    private int portProblem(PortForm form, RouterView.Port port) {
        if (nameProblem(form.name) != null) return 0;
        var subnet = form.auto ? port.auto() ? cidrOrNull(port.address()) : null : cidrOrNull(form.address);
        if (!form.auto && subnet == null) return 1;
        if (form.dhcp && form.customRange && subnet != null) {
            var first = ipOrNull(form.first);
            var last = ipOrNull(form.last);
            if (first == null || last == null || !inside(subnet, form.first) || !inside(subnet, form.last)
                    || first.compareTo(last) > 0) {
                return 2;
            }
        }
        return form.customDns && !dnsValid(form) ? 3 : -1;
    }

    private static boolean dnsValid(PortForm form) {
        var servers = form.servers();
        return !servers.isEmpty() && servers.size() <= 4 && servers.stream().noneMatch(s -> ipOrNull(s) == null);
    }

    private void portBasics(Dialog d, PortForm form, RouterView.Port port, int side) {
        d.text("name", t("field.port_name"), t("field.port_name.tip"), form.name, 32, v -> form.name = v,
                () -> nameProblem(form.name));
        d.field(t("field.port_on"), t("field.port_on.tip"), toggle("toggle-enabled", form.enabled,
                v -> form.enabled = v));
        d.add(Ui.button("reset-port-" + side, t("port.reset"), Icon.RESET, Btn.Style.GHOST, accent, () -> {
            closeDialog();
            confirm(t("port.reset"), t("port.reset.text", portName(port)), t("reset"), () -> resetPort(port));
        }));
    }

    private void portAddress(Dialog d, PortForm form, RouterView.Port port) {
        d.field(t("field.address_mode"), t("field.address_mode.tip"), segmented("seg-address",
                form.auto ? 0 : 1, i -> {
                    form.auto = i == 0;
                    d.rebuild();
                }, "automatic", "manual"));
        if (!form.auto) {
            d.text("address", t("field.address"), t("field.address.tip"), form.address, 18,
                    v -> {
                        form.address = v;
                        // A range of one's own follows the subnet, also when its part is never opened.
                        var typed = cidrOrNull(v);
                        if (typed != null && !typed.canonical().toString().equals(form.rangeSubnet)) {
                            form.rangeSubnet = typed.canonical().toString();
                            if (form.customRange) refit(form, typed);
                        }
                    },
                    () -> cidrOrNull(form.address) == null ? t("invalid.address_range") : null);
            d.add(Txt.wrapped(t("field.address.help"), Theme.MUTED));
        } else if (!port.address().isEmpty() && port.auto()) {
            d.add(Txt.wrapped(t("port.assigned", port.address()), Theme.MUTED));
        }
    }

    private void portDevices(Dialog d, PortForm form, Cidr subnet) {
        d.field(t("field.dhcp"), t("field.dhcp.tip"), toggle("toggle-dhcp", form.dhcp, v -> {
            form.dhcp = v;
            d.rebuild();
        }));
        if (form.dhcp && subnet != null) {
            d.field(t("field.range_mode"), t("field.range_mode.tip"), segmented("seg-range",
                    form.customRange ? 1 : 0, i -> {
                        form.customRange = i == 1;
                        if (form.customRange) refit(form, subnet);
                        d.rebuild();
                    }, "range.usual", "range.custom"));
            if (form.customRange) range(d, form, subnet);
        }
    }

    private void portDns(Dialog d, PortForm form) {
        d.field(t("field.dns_mode"), t("field.dns_mode.tip"), segmented("seg-dns", form.customDns ? 1 : 0, i -> {
            form.customDns = i == 1;
            d.rebuild();
        }, "dns.usual", "dns.custom"));
        d.add(Txt.wrapped(t("field.dns_mode.help"), Theme.MUTED));
        if (form.customDns) {
            d.text("dns", t("field.dns"), t("field.dns.tip"), form.dns, 70, v -> form.dns = v,
                    () -> dnsValid(form) ? null : t("invalid.dns"));
        }
    }

    private static void refit(PortForm form, Cidr subnet) {
        var range = LeaseRange.within(subnet, form.first, form.last);
        form.first = range.first();
        form.last = range.last();
    }

    private static boolean inside(Cidr subnet, String address) {
        return LeaseRange.inside(subnet, address);
    }

    /** Two handles over the host numbers of a /24 or smaller; typed ends for larger ranges. */
    private void range(Dialog d, PortForm form, Cidr subnet) {
        if (subnet.prefix() >= 24 && inside(subnet, form.first) && inside(subnet, form.last)) {
            int base = subnet.network().value();
            int top = subnet.broadcast().value() - base - 1;
            var words = Txt.line(t("range.from_to", form.first, form.last), Theme.TEXT);
            words.horizontalSizing(Sizing.fill(100));
            var slider = Slider.range(1, top, Ip4.parse(form.first).value() - base, Ip4.parse(form.last).value() - base,
                    accent, (low, high) -> {
                        form.first = new Ip4(base + low).toString();
                        form.last = new Ip4(base + high).toString();
                        words.text(t("range.from_to", form.first, form.last));
                    });
            slider.id("slider-range");
            slider.tooltip(t("field.range.tip"));
            d.add(words);
            d.add(slider);
        } else {
            d.text("first", t("field.first"), t("field.range.tip"), form.first, 15, v -> form.first = v,
                    () -> inside(subnet, form.first) ? null : t("invalid.outside", subnet.canonical().toString()));
            d.text("last", t("field.last"), t("field.range.tip"), form.last, 15, v -> form.last = v, () -> {
                if (!inside(subnet, form.last)) return t("invalid.outside", subnet.canonical().toString());
                var first = ipOrNull(form.first);
                return first != null && first.compareTo(ipOrNull(form.last)) > 0 ? t("invalid.range_order") : null;
            });
        }
    }

    private Toggle toggle(String id, boolean on, java.util.function.Consumer<Boolean> changed) {
        var out = new Toggle(on, accent, changed);
        out.id(id);
        return out;
    }

    private Segmented segmented(String id, int index, java.util.function.IntConsumer changed, String... keys) {
        var out = new Segmented(Arrays.stream(keys).map(Theme::t).toList(), index, accent, changed);
        out.id(id);
        return out;
    }

    // ---- devices ----

    private void devices(FlowLayout body) {
        if (view.devices().isEmpty()) {
            body.child(Ui.emptyState(Icon.MONITOR, t("devices.empty"), t("devices.empty.help"),
                    Ui.button("empty-help", t("show_me"), Icon.HELP, Btn.Style.PRIMARY, accent,
                            () -> openHelp(t("tip.connect")))));
            return;
        }
        var wanted = search.toLowerCase(Locale.ROOT).strip();
        int shown = 0;
        if (view.internet().role().equals("access") && view.devices().stream().anyMatch(DeviceRow::blocked)) {
            body.child(Ui.note(Icon.SHIELD, t("internet.blocked.note"), Theme.MUTED));
        }
        for (var device : view.devices()) {
            var name = deviceName(device);
            if (!wanted.isEmpty() && !name.getString().toLowerCase(Locale.ROOT).contains(wanted)
                    && !device.address().contains(wanted)) {
                continue;
            }
            shown++;
            var parts = new ArrayList<Component>();
            int colour = Theme.MUTED;
            if (device.blocked()) {
                parts.add(t("device.blocked"));
                colour = Theme.BAD;
            }
            if (!device.attached()) {
                parts.add(t("device.not_here"));
            } else {
                if (!device.online()) parts.add(t("device.off"));
                parts.add(device.address().isEmpty() ? t("device.no_address") : Component.literal(device.address()));
                if (!device.reserved().isEmpty()) parts.add(t("device.reserved"));
                parts.add(portName(device.port()));
            }
            var actions = new ArrayList<io.wispforest.owo.ui.core.Component>();
            actions.add(Ui.button("edit-device-" + device.id(), t("edit"), null, Btn.Style.GHOST, accent,
                    () -> deviceDialog(device)));
            actions.add(Ui.button("block-device-" + device.id(), t(device.blocked() ? "device.unblock" : "device.block"),
                    null, Btn.Style.NORMAL, accent, () -> {
                        if (device.blocked()) send(new ScreenAction.BlockDevice(device.id(), false));
                        else sendUndoable(new ScreenAction.BlockDevice(device.id(), true),
                                new ScreenAction.BlockDevice(device.id(), false));
                    }));
            body.child(Ui.listRow(deviceIcon(device), device.attached() && device.online() ? accent : Theme.OFF, name,
                    joined(parts.toArray(Component[]::new)), colour, actions));
        }
        if (shown == 0) body.child(Ui.note(Icon.SEARCH, t("search.none", search), Theme.MUTED));
    }

    private void forget(DeviceRow device) {
        sendUndoable(new ScreenAction.ForgetDevice(device.id()),
                new ScreenAction.RestoreDevice(device.id(), device.name(), device.reserved(), device.blocked()));
    }

    private void deviceDialog(DeviceRow device) {
        // What it has moved as of now: the row which was clicked may be older, as counters rebuild nothing.
        long moved = view.devices().stream().filter(d -> d.id().equals(device.id()))
                .mapToLong(d -> d.rxBytes() + d.txBytes()).findFirst().orElse(device.rxBytes() + device.txBytes());
        var name = new String[] { device.name() };
        var reserve = new boolean[] { !device.reserved().isEmpty() };
        var address = new String[] { reserve[0] ? device.reserved() : device.address() };
        var dialog = new Dialog[1];
        dialog[0] = new Dialog(t("device.title"), t("save"), d -> {
            d.text("name", t("field.device_name"), t("field.device_name.tip"), name[0], 32, v -> name[0] = v,
                    () -> nameProblem(name[0]));
            d.field(t("field.reserve"), t("field.reserve.tip"), toggle("toggle-reserve", reserve[0], v -> {
                reserve[0] = v;
                d.rebuild();
            }));
            if (reserve[0]) {
                d.text("reserved", t("field.reserved"), t("field.reserved.tip"), address[0], 15, v -> address[0] = v,
                        () -> reservationProblem(device, address[0]));
            }
            d.add(Ui.fact(t("fact.traffic"), Component.literal(bytes(moved))));
            d.add(Ui.fact(t("fact.hardware"), Component.literal(device.id())));
            if (!device.name().isEmpty() || !device.reserved().isEmpty() || device.blocked()) {
                d.add(Ui.button("forget-device-" + device.id(), t("device.forget"), Icon.TRASH, Btn.Style.GHOST,
                        accent, () -> {
                            closeDialog();
                            confirm(t("device.forget"), t("device.forget.text", deviceName(device)), t("remove"),
                                    () -> forget(device));
                        }));
            }
        }, () -> sendDialog(dialog[0], new ScreenAction.SaveDevice(device.id(), name[0],
                reserve[0] ? address[0].strip() : ""))).model(() -> Arrays.asList(name[0], reserve[0],
                        reserve[0] ? address[0] : ""));
        openDialog(dialog[0]);
    }

    private Component reservationProblem(DeviceRow device, String text) {
        var ip = ipOrNull(text);
        if (ip == null) return t("invalid.ip");
        boolean inside = false;
        for (var port : view.ports()) {
            var subnet = cidrOrNull(port.address());
            if (subnet == null) continue;
            if (subnet.address().equals(ip)) return t("invalid.router_address");
            inside |= subnet.contains(ip) && new Cidr(ip, subnet.prefix()).isHostAddress();
        }
        if (!inside) return t("invalid.not_ours");
        return view.devices().stream().anyMatch(o -> !o.id().equals(device.id()) && o.reserved().equals(ip.toString()))
                ? t("invalid.reserved_other") : null;
    }

    // ---- rules ----

    private enum Service {
        ANY("any", 0), WEB("web", 80), CHAT("chat", 6667), MAIL("mail", 25), DNS("dns", 53), PHONE("phone", 5060),
        CUSTOM("custom", -1);

        final String key;
        final int port;

        Service(String key, int port) {
            this.key = key;
            this.port = port;
        }

        static Service of(int low, int high) {
            if (low == 0) return ANY;
            for (var s : values()) if (s.port == low && low == high) return s;
            return CUSTOM;
        }

        Component label() {
            return port > 0 ? t("service." + key).copy().append(" (" + port + ")") : t("service." + key);
        }
    }

    /** A device's name if the address is one device's, else the address itself. */
    private Component addressName(String address) {
        if (address.isEmpty()) return t("anyone");
        var plain = address.endsWith("/32") ? address.substring(0, address.length() - 3) : address;
        return view.devices().stream().filter(d -> d.address().equals(plain)).findFirst()
                .map(NetScreen::deviceName).orElse(Component.literal(plain));
    }

    private Component ruleName(RuleRow rule) {
        var service = Service.of(rule.portLow(), rule.portHigh());
        Component what = switch (service) {
            case ANY -> rule.proto().isEmpty() ? t("rule.everything") : t("proto." + rule.proto());
            case CUSTOM -> t("rule.ports", rule.portLow() == rule.portHigh() ? String.valueOf(rule.portLow())
                    : rule.portLow() + "-" + rule.portHigh());
            default -> t("service." + service.key);
        };
        return t(rule.action().equals("allow") ? "rule.allow" : "rule.block", what);
    }

    private void rules(FlowLayout body) {
        if (view.rules().isEmpty()) {
            body.child(Ui.emptyState(Icon.SHIELD, t("rules.empty"), t("rules.empty.help"),
                    Ui.button("empty-add", t("rules.add"), Icon.PLUS, Btn.Style.PRIMARY, accent,
                            () -> ruleDialog(-1, null))));
            return;
        }
        body.child(Txt.wrapped(t("rules.order"), Theme.MUTED));
        for (int i = 0; i < view.rules().size(); i++) {
            var rule = view.rules().get(i);
            boolean allows = rule.action().equals("allow");
            int index = i;
            var up = Ui.iconButton("up-rule-" + i, Icon.UP, t("move_up"),
                    () -> send(new ScreenAction.MoveRule(index, index - 1)));
            up.enabled(i > 0);
            var down = Ui.iconButton("down-rule-" + i, Icon.DOWN, t("move_down"),
                    () -> send(new ScreenAction.MoveRule(index, index + 1)));
            down.enabled(i < view.rules().size() - 1);
            body.child(Ui.listRow(allows ? Icon.CHECK : Icon.BLOCK, allows ? Theme.GOOD : Theme.BAD,
                    ruleName(rule), t("rule.between", addressName(rule.from()),
                            rule.to().isEmpty() ? t("anywhere") : addressName(rule.to())),
                    Theme.MUTED, List.of(up, down,
                            Ui.iconButton("edit-rule-" + i, Icon.PENCIL, t("edit"), () -> ruleDialog(index, rule)),
                            Ui.iconButton("copy-rule-" + i, Icon.COPY, t("duplicate"),
                                    () -> send(new ScreenAction.AddRule(index + 1, rule))),
                            Ui.iconButton("delete-rule-" + i, Icon.TRASH, t("delete"),
                                    () -> {
                                        int shownAt = view.revision();
                                        confirm(t("rule.delete"), t("rule.delete.text", ruleName(rule)), t("delete"),
                                                () -> sendUndoable(shownAt, new ScreenAction.DeleteRule(index),
                                                        new ScreenAction.AddRule(index, rule)));
                                    }))));
        }
    }

    /** The form of a rule; {@code preset} decides which of it shows. */
    private static final class RuleForm {
        String preset = "block_device";
        /** "allow" or "block"; nothing until the player chooses. */
        String action = "";
        String from = "", to = "", fromText = "", toText = "", proto = "", ports = "";
        Service service = Service.ANY;

        Object snapshot() {
            return Arrays.asList(preset, action, from, to, fromText, toText, proto, service, ports);
        }
    }

    private static final String CUSTOM = "custom";

    private List<Option> addressOptions(Component any) {
        var out = new ArrayList<Option>();
        out.add(new Option("", any));
        for (var device : view.devices()) {
            if (device.address().isEmpty()) continue;
            out.add(new Option(device.address() + "/32",
                    deviceName(device).copy().append(" - " + device.address()), deviceIcon(device)));
        }
        out.add(new Option(CUSTOM, t("address.custom")));
        return out;
    }

    private static Component cidrProblem(String text) {
        if (text.isBlank()) return t("invalid.ip_or_range");
        try {
            if (text.indexOf('/') < 0) Ip4.parse(text.strip());
            else Cidr.parse(text.strip());
            return null;
        } catch (IllegalArgumentException e) {
            return t("invalid.ip_or_range");
        }
    }

    private static int[] portRange(String text) {
        var parts = text.strip().split("-", -1);
        if (parts.length > 2) return null;
        try {
            int low = Integer.parseInt(parts[0].strip());
            int high = parts.length == 2 ? Integer.parseInt(parts[1].strip()) : low;
            return low < 1 || high > 65535 || low > high ? null : new int[] { low, high };
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private void picker(Dialog d, RuleForm form, boolean from, Component label, Component any) {
        var options = addressOptions(any);
        var value = from ? form.from : form.to;
        d.field(label, t("field.who.tip"), dropdown(from ? "dd-from" : "dd-to", options, value, next -> {
            if (from) form.from = next;
            else form.to = next;
            d.rebuild();
        }));
        if (value.equals(CUSTOM)) {
            d.text(from ? "from" : "to", t("field.address_or_range"), t("field.address_or_range.tip"),
                    from ? form.fromText : form.toText, 18, v -> {
                        if (from) form.fromText = v;
                        else form.toText = v;
                    }, () -> cidrProblem(from ? form.fromText : form.toText));
        }
    }

    private void servicePicker(Dialog d, RuleForm form) {
        var options = Arrays.stream(Service.values()).map(s -> new Option(s.name(), s.label())).toList();
        d.field(t("field.service"), t("field.service.tip"), dropdown("dd-service", options, form.service.name(), v -> {
            form.service = Service.valueOf(v);
            d.rebuild();
        }));
        if (form.service == Service.CUSTOM) {
            d.text("ports", t("field.ports"), t("field.ports.tip"), form.ports, 11, v -> form.ports = v,
                    () -> portRange(form.ports) == null ? t("invalid.ports") : null);
        }
    }

    private static String chosen(String value, String typed) {
        return value.equals(CUSTOM) ? typed.strip() : value;
    }

    /** Adding offers ready-made rules; editing shows the whole rule. */
    private void ruleDialog(int index, RuleRow rule) {
        var form = new RuleForm();
        if (rule != null) {
            form.preset = CUSTOM;
            form.action = rule.action();
            form.proto = rule.proto();
            form.service = Service.of(rule.portLow(), rule.portHigh());
            form.ports = rule.portLow() == 0 ? "" : rule.portLow() == rule.portHigh() ? String.valueOf(rule.portLow())
                    : rule.portLow() + "-" + rule.portHigh();
            var known = addressOptions(t("anyone")).stream().map(Option::value).toList();
            form.from = known.contains(rule.from()) ? rule.from() : CUSTOM;
            form.fromText = form.from.equals(CUSTOM) ? rule.from() : "";
            form.to = known.contains(rule.to()) ? rule.to() : CUSTOM;
            form.toText = form.to.equals(CUSTOM) ? rule.to() : "";
        }
        var dialog = new Dialog[1];
        dialog[0] = new Dialog(t(rule == null ? "rules.add" : "rule.edit"), t("save"), d -> {
            if (rule == null) {
                var presets = List.of(new Option("block_device", t("preset.block_device")),
                        new Option("block_service", t("preset.block_service")),
                        new Option("web_only", t("preset.web_only")), new Option(CUSTOM, t("preset.custom")));
                d.field(t("field.preset"), null, dropdown("dd-preset", presets, form.preset, v -> {
                    form.preset = v;
                    d.rebuild();
                }));
            }
            switch (form.preset) {
                case "block_device" -> {
                    picker(d, form, true, t("field.device"), t("choose"));
                    d.add(Txt.wrapped(t("preset.block_device.help"), Theme.MUTED));
                    d.require(() -> form.from.isEmpty() ? t("invalid.choose_device") : null);
                }
                case "block_service" -> {
                    if (form.service == Service.ANY) form.service = Service.WEB;
                    servicePicker(d, form);
                    picker(d, form, true, t("field.for"), t("everyone"));
                }
                case "web_only" -> {
                    picker(d, form, true, t("field.for"), t("everyone"));
                    d.add(Txt.wrapped(t("preset.web_only.help"), Theme.MUTED));
                }
                default -> {
                    d.field(t("field.action"), t("field.action.tip"), segmented("seg-action",
                            List.of("block", "allow").indexOf(form.action), i -> {
                                form.action = i == 1 ? "allow" : "block";
                                d.rebuild();
                            }, "block", "allow"));
                    d.require(() -> form.action.isEmpty() ? t("invalid.choose_action") : null);
                    picker(d, form, true, t("field.from"), t("anyone"));
                    picker(d, form, false, t("field.to"), t("anywhere"));
                    servicePicker(d, form);
                    var kinds = List.of(new Option("", t("proto.any")), new Option("stream", t("proto.stream")),
                            new Option("datagram", t("proto.datagram")), new Option("icmp", t("proto.icmp")));
                    d.field(t("field.proto"), t("field.proto.tip"),
                            dropdown("dd-proto", kinds, form.proto, v -> form.proto = v));
                }
            }
        }, () -> {
            var from = chosen(form.from, form.fromText);
            ScreenAction action;
            if (form.preset.equals("web_only")) {
                action = new ScreenAction.WebOnly(from);
            } else {
                var ports = form.service == Service.CUSTOM ? portRange(form.ports)
                        : new int[] { Math.max(0, form.service.port), Math.max(0, form.service.port) };
                var row = switch (form.preset) {
                    case "block_device" -> new RuleRow("block", "", from, "", 0, 0);
                    case "block_service" -> new RuleRow("block", "", from, "", ports[0], ports[1]);
                    default -> new RuleRow(form.action, form.proto, from, chosen(form.to, form.toText), ports[0],
                            ports[1]);
                };
                action = rule == null ? new ScreenAction.AddRule(-1, row) : new ScreenAction.EditRule(index, row);
            }
            sendDialog(dialog[0], action);
        }).model(form::snapshot);
        dialog[0].byIndex = rule != null;
        openDialog(dialog[0]);
    }

    // ---- routes ----

    private Component via(RouterView.Route route) {
        if (route.via().isEmpty()) return t("route.direct", portName(route.side()));
        var hop = view.neighbours().stream().filter(n -> n.address().equals(route.via())).findFirst();
        Component name = hop.filter(n -> !n.name().isEmpty()).<Component>map(n -> Component.literal(n.name()))
                .orElse(Component.literal(route.via()));
        return t(route.side() < 0 ? "route.via_missing" : "route.via", name);
    }

    private void routes(FlowLayout body) {
        var manual = view.routes().stream().filter(r -> r.source() == RouterView.RouteSource.STATIC).toList();
        var others = view.routes().stream().filter(r -> r.source() != RouterView.RouteSource.STATIC).toList();
        body.child(Txt.wrapped(t("routes.help"), Theme.MUTED));
        // The server refuses routes of one's own on a home router, so none are offered.
        if (home()) {
            body.child(Ui.note(Icon.ROUTE, t("routes.home"), Theme.TEXT));
        } else if (manual.isEmpty()) {
            body.child(Ui.emptyState(Icon.ROUTE, t("routes.empty"), t("routes.empty.help"),
                    Ui.button("empty-add", t("routes.add"), Icon.PLUS, Btn.Style.PRIMARY, accent,
                            () -> routeDialog(null))));
        }
        for (var route : manual) {
            var id = route.prefix().replace('/', '-');
            body.child(Ui.listRow(Icon.ROUTE, route.side() < 0 ? Theme.WARN : accent,
                    Component.literal(route.prefix()), joined(via(route), t("route.priority", route.metric())),
                    route.side() < 0 ? Theme.WARN : Theme.MUTED, List.of(
                            Ui.iconButton("edit-route-" + id, Icon.PENCIL, t("edit"), () -> routeDialog(route)),
                            Ui.iconButton("delete-route-" + id, Icon.TRASH, t("delete"),
                                    () -> confirm(t("route.delete"), t("route.delete.text", route.prefix()),
                                            t("delete"), () -> sendUndoable(
                                                    new ScreenAction.DeleteRoute(route.prefix()),
                                                    new ScreenAction.SaveRoute("", route.prefix(), route.via(),
                                                            route.metric())))))));
        }
        body.child(Ui.button("auto-routes", t(showAutoRoutes ? "routes.auto.hide" : "routes.auto.show", others.size()),
                showAutoRoutes ? Icon.UP : Icon.DOWN, Btn.Style.GHOST, accent, () -> {
                    showAutoRoutes = !showAutoRoutes;
                    refresh();
                }));
        if (!showAutoRoutes) return;
        for (var route : others) {
            body.child(Ui.listRow(Icon.ROUTE, Theme.OFF, Component.literal(route.prefix()),
                    joined(t(route.source() == RouterView.RouteSource.CONNECTED ? "route.connected" : "route.auto"),
                            via(route)), Theme.MUTED, List.of()));
        }
    }

    private void routeDialog(RouterView.Route route) {
        var prefix = new String[] { route == null ? "" : route.prefix() };
        var hops = new ArrayList<Option>();
        for (var n : view.neighbours()) {
            if (n.address().isEmpty()) continue;
            var label = n.name().isEmpty() ? Component.literal(n.address())
                    : Component.literal(n.name() + " - " + n.address());
            hops.add(new Option(n.address(), label, Icon.ROUTER));
        }
        hops.add(new Option(CUSTOM, t("address.custom")));
        var hop = new String[] { route == null ? hops.getFirst().value()
                : hops.stream().anyMatch(o -> o.value().equals(route.via())) ? route.via() : CUSTOM };
        var typed = new String[] { route == null ? "" : route.via() };
        var metric = new int[] { route == null ? 1 : route.metric() };
        var dialog = new Dialog[1];
        dialog[0] = new Dialog(t(route == null ? "routes.add" : "route.edit"), t("save"), d -> {
            d.text("prefix", t("field.destination"), t("field.destination.tip"), prefix[0], 18, v -> prefix[0] = v,
                    () -> destinationProblem(route, prefix[0]));
            d.field(t("field.via"), t("field.via.tip"), dropdown("dd-via", hops, hop[0], v -> {
                hop[0] = v;
                d.rebuild();
            }));
            if (hop[0].equals(CUSTOM)) {
                d.text("via", t("field.via_address"), t("field.via.tip"), typed[0], 15, v -> typed[0] = v,
                        () -> ipOrNull(typed[0]) == null ? t("invalid.ip") : null);
            }
            var stepper = new Stepper(metric[0], 0, 1000, v -> metric[0] = v);
            stepper.id("stepper-metric");
            d.field(t("field.priority"), t("field.priority.tip"), stepper);
        }, () -> sendDialog(dialog[0], new ScreenAction.SaveRoute(route == null ? "" : route.prefix(),
                prefix[0].strip(), chosen(hop[0], typed[0]), metric[0])))
                .model(() -> Arrays.asList(prefix[0], chosen(hop[0], typed[0]), metric[0]));
        openDialog(dialog[0]);
    }

    private Component destinationProblem(RouterView.Route editing, String text) {
        Cidr prefix;
        try {
            prefix = Cidr.parse(text.strip()).canonical();
        } catch (IllegalArgumentException e) {
            return t("invalid.range");
        }
        var wanted = prefix.toString();
        return view.routes().stream().anyMatch(r -> r.source() == RouterView.RouteSource.STATIC
                && r.prefix().equals(wanted) && (editing == null || !editing.prefix().equals(wanted)))
                ? t("invalid.route_exists") : null;
    }

    // ---- customers ----

    private DeviceRow knownDevice(String id) {
        return view.devices().stream().filter(d -> d.id().equals(id)).findFirst().orElse(null);
    }

    private static Component timeLeft(long minutes) {
        if (minutes >= 48 * 60) return t("customers.days_left", (minutes + 60 * 24 - 1) / (60 * 24));
        if (minutes >= 120) return t("customers.hours_left", (minutes + 59) / 60);
        return t("customers.minutes_left", minutes);
    }

    private static Component speed(long rate) {
        return t("customers.speed", bytes(rate));
    }

    private void customers(FlowLayout body) {
        var access = view.access();
        var card = Ui.card();
        var row = Ui.row();
        var words = Ui.stretch();
        words.child(Txt.line(t("customers.everyone"), Theme.MUTED).horizontalSizing(Sizing.fill(100)));
        words.child(Txt.line(t(access.open() ? "customers.open" : "customers.closed"),
                access.open() ? Theme.GOOD : Theme.WARN).horizontalSizing(Sizing.fill(100)));
        row.child(words);
        row.child(Ui.button("edit-default", t("edit"), Icon.PENCIL, Btn.Style.NORMAL, accent, this::defaultDialog));
        card.child(row);
        if (!access.open()) {
            card.child(Ui.fact(t("customers.portal"), access.portal().isEmpty() ? t("customers.none")
                    : Component.literal(access.portal())));
        }
        body.child(card);
        if (view.customers().isEmpty()) {
            body.child(Ui.emptyState(Icon.GLOBE, t("customers.empty"), t("customers.empty.help"),
                    Ui.button("empty-add", t("customers.add"), Icon.PLUS, Btn.Style.PRIMARY, accent,
                            () -> customerDialog(null))));
            return;
        }
        if (view.customers().stream().anyMatch(RouterView.Customer::blocked)) {
            body.child(Ui.note(Icon.SHIELD, t("internet.blocked.note"), Theme.MUTED));
        }
        long busiest = view.customers().stream().mapToLong(RouterView.Customer::used).max().orElse(0);
        for (var customer : view.customers()) body.child(customerCard(customer, busiest));
    }

    /** State, speed, data left and end, as far as there are any. */
    private Component summary(RouterView.Customer customer) {
        var parts = new ArrayList<Component>();
        parts.add(t("customers.state." + customer.state()));
        if (customer.service() && !customer.state().equals("ended") && !customer.state().equals("used_up")) {
            if (customer.down() > 0) parts.add(speed(customer.down()));
            if (customer.bytes() >= 0) parts.add(t("customers.left", bytes(customer.bytes())));
            if (customer.minutes() >= 0) parts.add(timeLeft(customer.minutes()));
        }
        parts.add(t("customers.used", bytes(customer.used())));
        return joined(parts.toArray(Component[]::new));
    }

    private void block(RouterView.Customer customer) {
        var back = new ScreenAction.BlockDevice(customer.id(), false);
        if (customer.blocked()) send(back);
        else sendUndoable(new ScreenAction.BlockDevice(customer.id(), true), back);
    }

    private FlowLayout customerCard(RouterView.Customer customer, long busiest) {
        boolean out = switch (customer.state()) {
            case "ended", "used_up", "blocked" -> true;
            default -> false;
        };
        var actions = new ArrayList<io.wispforest.owo.ui.core.Component>();
        actions.add(Ui.iconButton("edit-customer-" + customer.id(), Icon.PENCIL, t("edit"),
                () -> customerDialog(customer)));
        actions.add(Ui.button("block-customer-" + customer.id(), t(customer.blocked() ? "device.unblock"
                : "device.block"), null, Btn.Style.NORMAL, accent, () -> block(customer)));
        var device = knownDevice(customer.id());
        var card = Ui.column();
        card.gap(0);
        var row = Ui.listRow(device == null ? Icon.PLUG : deviceIcon(device),
                out ? Theme.BAD : customer.online() ? accent : Theme.OFF, Component.literal(customer.name()),
                summary(customer), out ? Theme.BAD : Theme.MUTED, actions);
        row.tooltip(joined(Component.literal(customer.name()), Component.literal(customer.address()),
                summary(customer)));
        card.child(row);
        // How busy this one is beside the others; grey, so that the busiest does not look used up.
        card.child(new Bar(busiest == 0 ? 0 : (float) customer.used() / busiest, out ? Theme.BAD : Theme.OFF));
        return card;
    }

    /** What the customer form chose; -2 keeps what there is. */
    private static final class CustomerForm {
        String device = "", name = "";
        long rate, bytes = -1, minutes;
        boolean service = true;

        Object snapshot() {
            return Arrays.asList(device, name, rate, bytes, minutes, service);
        }
    }

    private List<Option> amounts(List<Option> fixed, Component keep) {
        var out = new ArrayList<Option>();
        if (keep != null) out.add(new Option("-2", keep));
        out.addAll(fixed);
        return out;
    }

    /** One page for houses, phones and devices alike. */
    private void customerDialog(RouterView.Customer customer) {
        boolean served = customer != null && customer.service();
        var form = new CustomerForm();
        if (customer != null) {
            form.device = customer.id();
            form.name = customer.given();
            form.service = served;
        }
        if (served) {
            form.rate = -2;
            form.bytes = -2;
            form.minutes = -2;
        }
        var devices = view.devices().stream()
                .filter(d -> view.customers().stream().noneMatch(c -> c.id().equals(d.id())))
                .map(d -> new Option(d.id(), deviceName(d), deviceIcon(d))).toList();
        var tab = new int[1];
        var tabs = List.of("customers.tab.device", "customers.tab.limits");
        var dialog = new Dialog[1];
        dialog[0] = new Dialog(t(customer != null ? "customers.edit" : "customers.add"), t("save"), d -> {
            d.add(dialogTabs(d, tab, tabs));
            if (tab[0] == 1) {
                d.field(t("field.service"), t("field.service.tip"), toggle("toggle-service", form.service, v -> {
                    form.service = v;
                    d.rebuild();
                }));
                if (form.service) serviceLimits(d, form, customer, served);
                else d.add(Txt.wrapped(t(view.access().open() ? "customers.no_service.open"
                        : "customers.no_service.closed"), Theme.MUTED));
                d.require(() -> (customer == null && form.device.isEmpty()) || nameProblem(form.name) != null
                        ? t("invalid.see_tab", t(tabs.get(0))) : null);
                return;
            }
            if (customer == null) {
                var options = new ArrayList<Option>();
                options.add(new Option("", t("choose")));
                options.addAll(devices);
                d.field(t("field.device"), t("field.customer.tip"), dropdown("dd-customer", options, form.device,
                        v -> {
                            form.device = v;
                            d.rebuild();
                        }));
                d.require(() -> form.device.isEmpty() ? t("invalid.choose_device") : null);
            }
            d.text("name", t("field.device_name"), t("field.customer_name.tip"), form.name, 32,
                    v -> form.name = v, () -> nameProblem(form.name));
            if (customer != null) {
                if (!customer.address().isEmpty()) {
                    d.add(Ui.fact(t("fact.customer_address"), Component.literal(customer.address())));
                }
                d.add(Ui.fact(t("fact.traffic"), Component.literal(bytes(customer.used()))));
                d.add(Ui.button("block-dialog", t(customer.blocked() ? "device.unblock" : "device.block"), null,
                        Btn.Style.GHOST, accent, () -> {
                            closeDialog();
                            block(customer);
                        }));
            }
        }, () -> sendDialog(dialog[0], new ScreenAction.SaveCustomer(form.device, form.name, form.rate, form.bytes,
                form.minutes, form.service))).model(form::snapshot);
        openDialog(dialog[0]);
    }

    private void serviceLimits(Dialog d, CustomerForm form, RouterView.Customer customer, boolean editing) {
        var data = amounts(List.of(new Option("-1", t("customers.unlimited")), new Option("1000000", t("data.1")),
                new Option("10000000", t("data.10")), new Option("100000000", t("data.100")),
                new Option("1000000000", t("data.1000"))), !editing ? null : customer.bytes() < 0
                        ? t("customers.keep", t("customers.unlimited"))
                        : t("customers.keep", t("customers.left", bytes(customer.bytes()))));
        d.field(t("field.service_data"), t("field.service_data.tip"), dropdown("dd-service-data", data,
                String.valueOf(form.bytes), v -> form.bytes = Long.parseLong(v)));
        var speeds = amounts(List.of(new Option("0", t("customers.unlimited")), new Option("2000", speed(2_000)),
                new Option("10000", speed(10_000)), new Option("50000", speed(50_000)),
                new Option("200000", speed(200_000))), !editing ? null : customer.down() == 0
                        ? t("customers.keep", t("customers.unlimited"))
                        : t("customers.keep", speed(customer.down())));
        d.field(t("field.service_speed"), t("field.service_speed.tip"), dropdown("dd-service-speed", speeds,
                String.valueOf(form.rate), v -> form.rate = Long.parseLong(v)));
        var ends = amounts(List.of(new Option("0", t("customers.never")), new Option("60", t("time.hour")),
                new Option("1440", t("time.day")), new Option("10080", t("time.week")),
                new Option("43200", t("time.month"))), !editing ? null : customer.minutes() < 0
                        ? t("customers.keep", t("customers.never"))
                        : t("customers.keep", timeLeft(customer.minutes())));
        d.field(t("field.service_ends"), t("field.service_ends.tip"), dropdown("dd-service-ends", ends,
                String.valueOf(form.minutes), v -> form.minutes = Long.parseLong(v)));
    }

    private static final class DefaultForm {
        boolean open;
        String portal, free;

        DefaultForm(RouterView.Access from) {
            open = from.open();
            portal = from.portal();
            free = String.join(", ", from.free());
        }

        List<String> addresses() {
            return Arrays.stream(free.split("[, ]+")).filter(s -> !s.isEmpty()).toList();
        }

        Object snapshot() {
            return Arrays.asList(open, open ? "" : portal, open ? "" : free);
        }
    }

    private static Component portalProblem(String text) {
        var value = text.strip();
        return value.isEmpty() || value.startsWith("https://") && value.length() > 8 && value.indexOf(' ') < 0
                ? null : t("invalid.portal");
    }

    private static Component freeProblem(List<String> addresses) {
        if (addresses.size() > 16) return t("invalid.too_many_free");
        return addresses.stream().anyMatch(a -> cidrProblem(a) != null) ? t("invalid.ip_or_range") : null;
    }

    private void defaultDialog() {
        var form = new DefaultForm(view.access());
        var dialog = new Dialog[1];
        dialog[0] = new Dialog(t("customers.everyone"), t("save"), d -> {
            d.field(t("field.service_default"), t("field.service_default.tip"), segmented("seg-default",
                    form.open ? 0 : 1, i -> {
                        form.open = i == 0;
                        d.rebuild();
                    }, "customers.default.open", "customers.default.closed"));
            if (form.open) {
                d.add(Txt.wrapped(t("customers.open.help"), Theme.MUTED));
                return;
            }
            d.add(Txt.wrapped(t("customers.closed.help"), Theme.MUTED));
            d.text("portal", t("customers.portal"), t("field.portal.tip"), form.portal, 200, v -> form.portal = v,
                    () -> portalProblem(form.portal));
            d.text("free", t("field.free"), t("field.free.tip"), form.free, 200, v -> form.free = v,
                    () -> freeProblem(form.addresses()));
            var options = new ArrayList<Option>();
            options.add(new Option("", t("choose")));
            for (var device : view.devices()) {
                if (device.address().isEmpty() || form.addresses().contains(device.address())) continue;
                options.add(new Option(device.address(), deviceName(device).copy().append(" - " + device.address()),
                        deviceIcon(device)));
            }
            d.field(t("field.free_add"), t("field.free_add.tip"), dropdown("dd-free", options, "", v -> {
                if (v.isEmpty()) return;
                form.free = form.free.isBlank() ? v : form.free + ", " + v;
                d.rebuild();
            }));
        }, () -> sendDialog(dialog[0], new ScreenAction.SetAccessRules(form.open, form.open ? "" : form.portal.strip(),
                form.open ? List.of() : form.addresses()))).model(form::snapshot);
        openDialog(dialog[0]);
    }

    // ---- internet ----

    private static final List<String> ROLES = List.of("home", "routed", "access", "border");

    private void internet(FlowLayout body) {
        var net = view.internet();
        var card = Ui.card();
        var row = Ui.row();
        var words = Ui.stretch();
        words.child(Txt.line(t("internet.role"), Theme.MUTED).horizontalSizing(Sizing.fill(100)));
        words.child(Txt.line(t("internet.role." + net.role()), Theme.TEXT).horizontalSizing(Sizing.fill(100)));
        row.child(words);
        if (!homeOnly()) {
            row.child(Ui.button("role", t("change"), Icon.PENCIL, Btn.Style.NORMAL, accent, this::roleDialog));
        }
        card.child(row);
        if (net.role().equals("home")) {
            card.child(Ui.fact(t("internet.state"), t("internet.state." + net.state())));
            card.child(Ui.fact(t("internet.port"), net.wanSide() < 0 ? t("internet.port.none")
                    : sideName(net.wanSide())));
            if (!net.address().isEmpty()) {
                card.child(Ui.fact(t("internet.address"), Component.literal(net.address())));
            }
            card.child(Ui.fact(t("internet.connections"), Component.literal(net.mappings() + " / " + net.limit())));
            if (!net.providerName().isEmpty()) {
                card.child(Ui.fact(t("internet.provider"), Component.literal(net.providerName())));
            }
        }
        if (net.role().equals("access") || net.role().equals("border")) {
            card.child(Ui.fact(t("internet.provider"), net.provider().isEmpty() ? t("internet.provider.none")
                    : net.providerName().isEmpty() ? t("internet.provider.wrong", net.provider())
                    : Component.literal(net.providerName() + " (AS" + net.provider() + ")")));
            card.child(Ui.button("provider", t("internet.provider.set"), Icon.PENCIL, Btn.Style.NORMAL, accent,
                    this::providerDialog));
        }
        body.child(card);
        if (net.role().equals("home") && !net.uplink().isEmpty()) uplink(body);
        if (net.role().equals("home")) forwards(body);
    }

    private void forwards(FlowLayout body) {
        body.child(Ui.heading(t("internet.forwards")));
        if (view.internet().forwards().isEmpty()) {
            body.child(Ui.note(Icon.SHIELD, t("internet.forwards.none"), Theme.MUTED));
        }
        for (var forward : view.internet().forwards()) {
            var ports = forward.first() == forward.last() ? Integer.toString(forward.first())
                    : forward.first() + "-" + forward.last();
            var title = forward.name().isEmpty() ? Component.literal(forward.proto() + " " + ports)
                    : Component.literal(forward.name());
            var summary = Component.literal(forward.proto() + " " + ports + " > " + forward.to() + ":"
                    + forward.toPort());
            var remove = Ui.iconButton("remove-" + forward.proto() + forward.first(), Icon.TRASH, t("remove"),
                    () -> send(new ScreenAction.RemoveForward(forward.proto(), forward.first())));
            body.child(Ui.listRow(Icon.ROUTE, accent, title, summary, Theme.MUTED, List.of(remove)));
        }
    }

    /** Whose network a house is on, and what it gets there. */
    private void uplink(FlowLayout body) {
        body.child(Ui.heading(t("internet.line")));
        for (var uplink : view.internet().uplink()) {
            boolean served = uplink.state().equals("active");
            var parts = new ArrayList<Component>();
            if (!served) parts.add(t("internet.restricted"));
            else {
                parts.add(uplink.down() > 0 ? t("internet.speed", bytes(uplink.down())) : t("internet.full_speed"));
                parts.add(uplink.bytes() >= 0 ? t("internet.data_left", bytes(uplink.bytes())) : t("internet.no_cap"));
                parts.add(uplink.minutes() >= 0 ? timeLeft(uplink.minutes()) : t("internet.no_end"));
            }
            var summary = joined(parts.toArray(Component[]::new));
            var row = Ui.listRow(Icon.PLUG, served ? Theme.GOOD : Theme.WARN, Component.literal(uplink.name()),
                    summary, Theme.MUTED, List.of());
            row.tooltip(joined(Component.literal(uplink.address()), summary));
            body.child(row);
        }
    }

    private boolean customersOnCable() {
        return view.customers().stream().anyMatch(RouterView.Customer::online);
    }

    private void roleDialog() {
        var net = view.internet();
        var role = new int[] { Math.max(0, ROLES.indexOf(net.role())) };
        var wan = new int[] { net.wanSet() };
        var dialog = new Dialog[1];
        dialog[0] = new Dialog(t("internet.role"), t("next"), d -> {
            var choice = new Segmented(ROLES.stream().map(r -> t("internet.role.short." + r)).toList(), role[0],
                    accent, next -> {
                        role[0] = next;
                        d.rebuild();
                    });
            choice.id("seg-role");
            d.add(choice);
            d.add(Txt.wrapped(t("internet.role.help." + ROLES.get(role[0])), Theme.MUTED));
            if (role[0] != 0) return;
            var sides = new ArrayList<Component>();
            sides.add(t("internet.port.auto"));
            // Seven choices stand side by side here: the whole names of the sides are cut off.
            for (int side = 0; side < 6; side++) {
                sides.add(t("internet.port." + Direction.from3DDataValue(side).getName()));
            }
            var port = new Segmented(sides, wan[0] + 1, accent, next -> {
                wan[0] = next - 1;
                d.rebuild();
            });
            port.id("seg-wan");
            d.add(Txt.line(t("internet.port"), Theme.MUTED));
            d.add(port);
        }, () -> {
            var chosen = ROLES.get(role[0]);
            int side = role[0] == 0 ? wan[0] : -1;
            closeDialog();
            var dropped = dropped(chosen);
            if (dropped == null) send(new ScreenAction.SetRole(chosen, side));
            else confirm(t("internet.role.confirm", t("internet.role." + chosen)), dropped, t("internet.role.change"),
                    () -> send(new ScreenAction.SetRole(chosen, side)));
        }).model(() -> role[0] + ":" + wan[0]);
        openDialog(dialog[0]);
    }

    /** What a change to this role stops using, or null if nothing that is set up now. */
    private Component dropped(String role) {
        var net = view.internet();
        if (role.equals(net.role())) return null;
        var out = new ArrayList<Component>();
        if (net.role().equals("home") && !net.forwards().isEmpty()) {
            out.add(t("internet.drop.forwards", net.forwards().size()));
        }
        if (role.equals("home")) {
            long addresses = view.ports().stream().filter(p -> !p.auto()).count();
            long routes = view.routes().stream()
                    .filter(r -> r.source() == dev.trunkline.mod.gui.screen.RouterView.RouteSource.STATIC).count();
            if (addresses > 0) out.add(t("internet.drop.addresses", addresses));
            if (routes > 0) out.add(t("internet.drop.routes", routes));
            out.add(t("internet.drop.home"));
        }
        if (net.role().equals("access") && customersOnCable()) {
            out.add(t("internet.drop.lines", view.customers().stream().filter(RouterView.Customer::online).count()));
        }
        if (net.role().equals("border")) out.add(t("internet.drop.border"));
        return out.isEmpty() ? null : joined(out.toArray(Component[]::new));
    }

    private void providerDialog() {
        var value = new String[] { view.internet().provider() };
        var dialog = new Dialog[1];
        dialog[0] = new Dialog(t("internet.provider"), t("save"), d -> d.text("asn", t("internet.provider.number"),
                t("internet.provider.tip"), value[0], 10, v -> value[0] = v,
                () -> value[0].isBlank() || value[0].strip().matches("[0-9]{1,10}") ? null
                        : t("internet.provider.invalid")),
                () -> sendDialog(dialog[0], new ScreenAction.SetProvider(value[0].strip()))).model(() -> value[0]);
        openDialog(dialog[0]);
    }

    private static int portNumber(String text) {
        var value = text.strip();
        if (!value.matches("[0-9]{1,5}")) return -1;
        int number = Integer.parseInt(value);
        return number >= 1 && number <= 65535 ? number : -1;
    }

    private void forwardDialog() {
        var proto = new int[] { 0 };
        var value = new String[] { "", "", "" };
        var dialog = new Dialog[1];
        dialog[0] = new Dialog(t("internet.forward.add"), t("save"), d -> {
            var choice = new Segmented(List.of(t("internet.forward.stream"), t("internet.forward.datagram")),
                    proto[0], accent, next -> {
                        proto[0] = next;
                        d.rebuild();
                    });
            choice.id("seg-proto");
            d.add(choice);
            d.text("port", t("internet.forward.port"), t("internet.forward.port.tip"), value[0], 5,
                    v -> value[0] = v, () -> portNumber(value[0]) < 0 ? t("internet.forward.port.invalid") : null);
            d.text("address", t("internet.forward.to"), t("internet.forward.to.tip"), value[1], 15,
                    v -> value[1] = v, () -> value[1].strip().matches("([0-9]{1,3}\\.){3}[0-9]{1,3}") ? null
                            : t("invalid.ip"));
            d.text("name", t("field.name"), t("field.name.tip"), value[2], 32, v -> value[2] = v, () -> null);
        }, () -> {
            int port = portNumber(value[0]);
            sendDialog(dialog[0], new ScreenAction.AddForward(proto[0] == 0 ? "stream" : "datagram", port, port,
                    value[1].strip(), port, value[2].strip()));
        }).model(() -> proto[0] + String.join("|", value));
        openDialog(dialog[0]);
    }

    // ---- computers ----

    private void computers(FlowLayout body) {
        body.child(Txt.wrapped(t("computers.help"), Theme.MUTED));
        if (view.computers().isEmpty()) {
            body.child(Ui.emptyState(Icon.COMPUTER, t("computers.empty"), t("computers.empty.help"), null));
        }
        for (var computer : view.computers()) {
            var rights = new ArrayList<Component>();
            if (computer.lines()) rights.add(t("computers.lines"));
            if (computer.routes()) rights.add(t("computers.routes"));
            if (computer.settings()) rights.add(t("computers.settings"));
            var name = computer.label().isEmpty() ? t("device.computer", computer.id())
                    : joined(Component.literal(computer.label()), t("device.computer", computer.id()));
            var list = joined(rights.toArray(Component[]::new));
            var actions = new ArrayList<io.wispforest.owo.ui.core.Component>();
            if (computer.asking()) {
                actions.add(Ui.button("allow-" + computer.id(), t("computers.allow"), null, Btn.Style.PRIMARY, accent,
                        () -> send(new ScreenAction.Answer(computer.id(), true))));
                actions.add(Ui.button("refuse-" + computer.id(), t("computers.refuse"), null, Btn.Style.NORMAL,
                        accent, () -> send(new ScreenAction.Answer(computer.id(), false))));
            } else {
                actions.add(Ui.button("drop-" + computer.id(), t("remove"), null, Btn.Style.DANGER, accent,
                        () -> send(new ScreenAction.RemoveComputer(computer.id()))));
            }
            var row = Ui.listRow(Icon.COMPUTER, computer.asking() ? Theme.WARN : accent, name,
                    computer.asking() ? t("computers.asks", list) : list, Theme.MUTED, actions);
            row.tooltip(joined(name, list));
            body.child(row);
        }
    }

    private void links(FlowLayout body) {
        if (view.links().isEmpty()) return;
        body.child(Ui.heading(t("links.title")));
        for (int i = 0; i < view.links().size(); i++) {
            int at = i;
            var link = view.links().get(i);
            var card = Ui.card();
            var title = link.port() < 0 || link.port() > 5 ? Component.literal(link.neighbour())
                    : joined(portName(link.port()), Component.literal(link.neighbour()));
            card.child(Txt.line(title, Theme.TEXT).horizontalSizing(Sizing.fill(100)));
            var figures = Txt.line(Component.empty(), Theme.MUTED);
            live(() -> {
                if (at >= view.links().size()) return;
                var now = view.links().get(at);
                figures.text(!now.up() ? t("links.down")
                        : t("links.figures", bytes(now.limit()), bytes(now.use()), now.queueUs() / 1000, now.drops()));
            });
            card.child(figures.horizontalSizing(Sizing.fill(100)));
            body.child(card);
        }
    }

    // ---- traffic ----

    private void traffic(FlowLayout body) {
        links(body);
        var linked = view.ports().stream().filter(Port::linked).toList();
        if (linked.isEmpty()) {
            body.child(Ui.emptyState(Icon.GRAPH, t("traffic.empty"), t("tip.connect"), null));
            return;
        }
        body.child(Txt.wrapped(t("traffic.legend"), Theme.MUTED));
        for (var port : linked) {
            var card = Ui.card();
            var row = Ui.row();
            var words = Ui.stretch();
            words.child(Txt.line(portName(port), Theme.TEXT).horizontalSizing(Sizing.fill(100)));
            row.child(words);
            var rate = rates[port.side()];
            var moving = Txt.line(Component.empty(), Theme.MUTED);
            row.child(moving);
            card.child(row);
            var graph = new Graph(rate::series, accent);
            live(() -> {
                var now = rate.now();
                var latest = view.ports().get(port.side());
                moving.text(t("traffic.now", bytes(now[0]), bytes(now[1])));
                graph.tooltip(t("traffic.total", bytes(latest.rxBytes()), bytes(latest.txBytes()), latest.drops()));
            });
            card.child(graph);
            body.child(card);
        }
    }

    // ---- settings ----

    private void settings(FlowLayout body) {
        nameCard(body, "rename", view.name(), () -> nameDialog("device_name", view.name()));
        business(body);

        body.child(Ui.heading(t("trusted.title")));
        body.child(Txt.wrapped(t("trusted.help"), Theme.MUTED));
        if (view.neighbours().isEmpty()) {
            body.child(Ui.note(Icon.ROUTER, t("trusted.empty"), Theme.MUTED));
        }
        for (var other : view.neighbours()) {
            var name = other.name().isEmpty() ? t("router.other", other.id().substring(12))
                    : Component.literal(other.name());
            var toggle = toggle("trust-" + other.id(), other.trusted(),
                    v -> send(new ScreenAction.Trust(other.id(), v)));
            toggle.tooltip(t("trusted.tip"));
            body.child(Ui.listRow(Icon.ROUTER, other.side() < 0 ? Theme.OFF : accent, name,
                    other.side() < 0 ? t("device.not_here")
                            : joined(Component.literal(other.address()), portName(other.side())),
                    Theme.MUTED, List.of(toggle)));
        }

        body.child(Ui.button("advanced", t("advanced"), showAdvanced ? Icon.UP : Icon.DOWN, Btn.Style.GHOST, accent,
                () -> {
                    showAdvanced = !showAdvanced;
                    refresh();
                }));
        if (showAdvanced) {
            var facts = Ui.card();
            facts.child(Ui.fact(t("fact.hardware"), Component.literal(view.deviceId())));
            facts.child(Ui.fact(t("fact.position"), Component.literal(view.pos().toShortString())));
            facts.child(Ui.fact(t("fact.owner"), view.owner().isEmpty() ? t("fact.nobody")
                    : Component.literal(view.owner())));
            var packets = Txt.line(Component.empty(), Theme.TEXT);
            var dropped = Txt.line(Component.empty(), Theme.TEXT);
            live(() -> {
                long rx = 0, tx = 0, drops = 0;
                for (var p : view.ports()) {
                    rx += p.rxPackets();
                    tx += p.txPackets();
                    drops += p.drops();
                }
                packets.text(t("fact.packets.value", rx, tx));
                dropped.text(Component.literal(String.valueOf(drops)));
            });
            facts.child(Ui.fact(t("fact.packets"), packets));
            facts.child(Ui.fact(t("fact.drops"), dropped));
            body.child(facts);
        }
    }

    // ---- what customers and other routers are offered ----

    private Component routerName(String id) {
        for (var other : view.neighbours()) {
            if (other.id().equals(id) && !other.name().isEmpty()) return Component.literal(other.name());
        }
        return t("router.other", id.substring(Math.min(12, id.length())));
    }

    private void business(FlowLayout body) {
        var business = view.business();
        body.child(Ui.heading(t("business.suggest.title")));
        body.child(Txt.wrapped(t("business.suggest.help"), Theme.MUTED));
        var card = Ui.card();
        var row = Ui.row();
        var words = Ui.stretch();
        var hosts = List.of(business.home(), business.search(), business.directory());
        var labels = List.of("business.home", "business.search", "business.directory");
        for (int i = 0; i < hosts.size(); i++) {
            words.child(Txt.line(t(labels.get(i), hosts.get(i).isEmpty() ? t("business.none")
                    : Component.literal(hosts.get(i))), Theme.TEXT).horizontalSizing(Sizing.fill(100)));
        }
        row.child(words);
        row.child(Ui.button("edit-suggestions", t("edit"), Icon.PENCIL, Btn.Style.NORMAL, accent,
                this::suggestionDialog));
        card.child(row);
        body.child(card);

        body.child(Ui.heading(t("business.transit.title")));
        body.child(Txt.wrapped(t("business.transit.help"), Theme.MUTED));
        var policy = toggle("transit-policy", business.agreementsOnly(),
                v -> send(new ScreenAction.SetTransitPolicy(v)));
        policy.tooltip(t("business.transit.only.tip"));
        body.child(Ui.listRow(Icon.SHIELD, accent, t("business.transit.only"), t("business.transit.only.tip"),
                Theme.MUTED, List.of(policy)));
        var sold = new java.util.HashSet<String>();
        for (var deal : business.deals()) {
            if (deal.selling()) sold.add(deal.router());
            var buttons = new ArrayList<io.wispforest.owo.ui.core.Component>();
            var key = (deal.selling() ? "sell-" : "buy-") + deal.router();
            if (deal.selling()) {
                boolean suspended = deal.state().equals("suspended");
                buttons.add(Ui.button("suspend-" + key, t(suspended ? "business.resume" : "business.suspend"), null,
                        Btn.Style.GHOST, accent, () -> send(new ScreenAction.ChangeTransit(deal.router(),
                                suspended ? ScreenAction.TransitStep.RESUME : ScreenAction.TransitStep.SUSPEND))));
                buttons.add(Ui.iconButton("change-" + key, Icon.PENCIL, t("edit"),
                        () -> offerDialog(deal.router(), deal.rate(), deal.allowance())));
                buttons.add(Ui.iconButton("remove-" + key, Icon.TRASH, t("remove"),
                        () -> confirm(t("business.remove.title"), t("business.remove.text", routerName(deal.router())),
                                t("remove"), () -> send(new ScreenAction.ChangeTransit(deal.router(),
                                        ScreenAction.TransitStep.REMOVE)))));
            } else {
                buttons.add(Ui.button("accept-" + key, t(deal.accepted() ? "business.stop" : "business.accept"), null,
                        deal.accepted() ? Btn.Style.GHOST : Btn.Style.PRIMARY, accent,
                        () -> send(new ScreenAction.ChangeTransit(deal.router(), deal.accepted()
                                ? ScreenAction.TransitStep.DECLINE : ScreenAction.TransitStep.ACCEPT))));
            }
            body.child(Ui.listRow(Icon.ROUTER, deal.state().equals("active") ? Theme.GOOD : Theme.WARN,
                    t(deal.selling() ? "business.sells_to" : "business.buys_from", routerName(deal.router())),
                    joined(t("business.state." + deal.state()), BusinessParts.limits(deal.rate(), deal.allowance()),
                            t("business.moved", bytes(deal.moved()))),
                    Theme.MUTED, buttons));
        }
        for (var other : view.neighbours()) {
            if (other.side() < 0 || sold.contains(other.id())) continue;
            body.child(Ui.listRow(Icon.ROUTER, accent, routerName(other.id()), t("business.neighbour"), Theme.MUTED,
                    List.of(Ui.button("offer-" + other.id(), t("business.offer"), Icon.PLUS, Btn.Style.NORMAL, accent,
                            () -> offerDialog(other.id(), 0, -1)))));
        }
    }

    private void suggestionDialog() {
        var business = view.business();
        var value = new String[] { business.home(), business.search(), business.directory() };
        var names = List.of("home", "search", "directory");
        var dialog = new Dialog[1];
        dialog[0] = new Dialog(t("business.suggest.title"), t("save"), d -> {
            for (int i = 0; i < value.length; i++) {
                int at = i;
                d.text(names.get(i), t("business.field." + names.get(i)), t("business.field.tip"), value[i],
                        dev.trunkline.core.router.Suggestions.MAX_HOST, v -> value[at] = v, () -> null);
            }
        }, () -> sendDialog(dialog[0], new ScreenAction.SetSuggestions(value[0], value[1], value[2])))
                .model(() -> String.join("\n", value));
        openDialog(dialog[0]);
    }

    private void offerDialog(String router, long rate, long allowance) {
        var value = new String[] { BusinessParts.rateText(rate), BusinessParts.dataText(allowance) };
        var dialog = new Dialog[1];
        dialog[0] = new Dialog(t("business.offer.title"), t("save"), d -> {
            d.add(Txt.wrapped(t("business.offer.help", routerName(router)), Theme.MUTED));
            d.text("rate", t("business.field.rate"), t("business.field.rate.tip"), value[0], 10, v -> value[0] = v,
                    () -> BusinessParts.rateProblem(value[0]));
            d.text("data", t("business.field.data"), t("business.field.data.tip"), value[1], 10, v -> value[1] = v,
                    () -> BusinessParts.dataProblem(value[1]));
        }, () -> sendDialog(dialog[0], new ScreenAction.OfferTransit(router, BusinessParts.rate(value[0]),
                BusinessParts.data(value[1])))).model(() -> String.join("\n", value));
        openDialog(dialog[0]);
    }
}
