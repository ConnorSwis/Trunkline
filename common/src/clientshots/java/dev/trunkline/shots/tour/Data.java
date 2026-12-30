package dev.trunkline.shots.tour;

import dev.trunkline.mod.fax.FaxView;
import dev.trunkline.mod.gui.phone.CallViews;
import dev.trunkline.mod.gui.phone.DeskView;
import dev.trunkline.mod.gui.phone.PhoneView;
import dev.trunkline.mod.gui.phone.SetupView;
import dev.trunkline.mod.gui.phone.page.AppsView;
import dev.trunkline.mod.gui.phone.page.SimView;
import dev.trunkline.mod.gui.phone.page.SuggestView;
import dev.trunkline.mod.gui.screen.Attached;
import dev.trunkline.mod.gui.screen.BackboneView;
import dev.trunkline.mod.gui.screen.DeviceRow;
import dev.trunkline.mod.gui.screen.Health;
import dev.trunkline.mod.gui.screen.NicView;
import dev.trunkline.mod.gui.screen.RadioView;
import dev.trunkline.mod.gui.screen.RouterView;
import dev.trunkline.mod.gui.screen.SwitchView;
import dev.trunkline.mod.gui.services.ServiceView;
import java.util.ArrayList;
import java.util.List;
import java.util.function.IntFunction;
import java.util.stream.IntStream;
import net.minecraft.core.BlockPos;

/** Made-up views with the longest names, addresses and messages a screen can be given, and empty ones. */
final class Data {
    private Data() {
    }

    static final String PHONE = "tour-phone";
    static final String NAME = "Bartholomew Longname-Vanderbilt";
    static final String NUMBER = "4400123456789012";
    static final String DOMAIN = "very-long-town-name.example-domain.craft";
    static final String ADDRESS = NUMBER + "@" + DOMAIN;
    static final String SSID = "The Longest Network Name In Town";
    static final String HOST = "shop." + DOMAIN;
    static final String URL = "https://" + HOST + "/catalogue/autumn/index.lhtml?page=12";
    static final String WORD = "Supercalifragilisticexpialidocious_without_any_space_at_all_1234567890";
    static final String TEXT = "Meet me at the old mill by the river after sunset and bring the two maps, " + WORD;
    static final String IP = "203.0.113.254";
    static final long AT = 1_700_000_000L;
    static final BlockPos POS = new BlockPos(-29999999, -64, 29999999);

    static <T> List<T> many(int count, IntFunction<T> one) {
        return IntStream.range(0, count).mapToObj(one).toList();
    }

    // ---- cellphone ----

    static PhoneView.CallRow call(String state, boolean outgoing, boolean verified, String reason) {
        return new PhoneView.CallRow(state, "call-1", ADDRESS, NAME, IP, outgoing, false, false,
                !state.equals("ringing_in"), 3754, "ready", reason, verified);
    }

    static CallViews.LineRow line(String id, String state, boolean held, boolean waiting, boolean conference,
            boolean hosting, List<CallViews.MemberRow> members, int position, List<PhoneView.OptionRow> menu,
            String transfer) {
        return new CallViews.LineRow(id, state, ADDRESS, NAME, true, true, true, held, false, waiting, conference,
                hosting, members, position, position >= 0 ? "Customer service of " + NAME : "",
                menu.isEmpty() ? "" : "Welcome. " + TEXT, menu, transfer, false);
    }

    /** Every field a test page changes; the rest is what a full phone of a busy player looks like. */
    static final class Cell {
        String number = NUMBER;
        String signup = "";
        String carrier = DOMAIN;
        String plan = "";
        int signal = 3;
        boolean full = true;
        boolean manual;
        PhoneView.CallRow call = PhoneView.CallRow.NONE;
        CallViews.CallsRow calls = CallViews.CallsRow.NONE;
        PhoneView.WebRow web = PhoneView.WebRow.NONE;
        /** The state of the confirm sheet, or "" for none. */
        String confirm = "";
        boolean pin;
        int pinWait;
        PhoneView view() {
            var contacts = !full ? List.<PhoneView.ContactRow>of() : many(10, i -> new PhoneView.ContactRow(i + 1,
                    i == 0 ? NAME : "Contact " + i, i == 0 ? ADDRESS : "555010" + i, i == 0 ? TEXT : ""));
            var recents = !full ? List.<PhoneView.RecentRow>of() : many(10, i -> new PhoneView.RecentRow(i + 1,
                    i < 3 ? ADDRESS : "555010" + i, i % 3 == 0 ? NAME : "", i % 2 == 0, i % 4 != 1, AT + i, 3754,
                    i % 5 != 3, i % 4 == 1 ? "not_found" : ""));
            var texts = !full ? List.<PhoneView.TextRow>of() : many(10, i -> new PhoneView.TextRow(i + 1,
                    i == 0 ? ADDRESS : "555010" + i, i == 0 ? NAME : "", i == 1 ? "ok" : TEXT, AT + i, i < 2, i == 4,
                    i == 4 ? "peer_lost" : "", i % 3 != 1, IP));
            var bookmarks = !full ? List.<PhoneView.BookmarkRow>of()
                    : many(6, i -> new PhoneView.BookmarkRow(i + 1, NAME + " catalogue", URL));
            var networks = !full ? List.<PhoneView.NetworkRow>of() : many(7, i -> new PhoneView.NetworkRow("n" + i,
                    i == 0 ? SSID : "Network " + i, i % 2 == 0 ? "ap" : "tower", i % 3 != 2, i == 0, DOMAIN,
                    i % 4 + 1, i < 2 ? i + 1 : 0, i == 3 ? "sim_new" : ""));
            var known = !full ? List.<PhoneView.KnownRow>of() : many(4, i -> new PhoneView.KnownRow(i + 1,
                    i == 0 ? SSID : "Known " + i, i % 2 == 0 ? "ap" : "tower", true, i % 2 == 0, i == 2, i != 3,
                    i == 0, 3));
            var asking = confirm.isEmpty() ? new PhoneView.ConfirmRow("", "", "", "", "", 0, "", "", pin, pinWait)
                    : new PhoneView.ConfirmRow(confirm, "c1", NAME, DOMAIN,
                            (TEXT + "\n").repeat(3) + "Order 123456: " + WORD, 300, "",
                            confirm.equals("failed") ? "expired" : "", pin, pinWait);
            var prefs = new CallViews.PrefsRow(full ? List.of("5550102", ADDRESS) : List.of(), full, full ? ADDRESS : "", full ? 1 : 0,
                    false, full ? 12 : 0, full ? 128 : 0);
            return new PhoneView(PHONE, number, number.isEmpty() ? "" : DOMAIN, "exchange." + DOMAIN,
                    !number.isEmpty(), signal > 0, IP, signal > 0 ? SSID : "", "wifi", signal, carrier,
                    full ? 128 : 0, call, signup, 1, false, 0, contacts, recents, texts, bookmarks,
                    networks, known, manual, true, web, List.of(), asking,
                    full ? many(3, i -> "Trust authority of " + NAME + " " + i) : List.of(), plan, calls, prefs);
        }
    }

    static PhoneView.WebRow page(boolean secure, boolean loading, String error) {
        var fields = List.of(
                new PhoneView.FieldRow("who", "text", "", "Your whole name as it is written in the town register", List.of(),
                        false),
                new PhoneView.FieldRow("pw", "password", "", "Password", List.of(), false),
                new PhoneView.FieldRow("agree", "checkbox", "1",
                        "I have read the rules of the market and agree to all of them", List.of(), true),
                new PhoneView.FieldRow("size", "select", "l", "Size", List.of(
                        new PhoneView.OptionRow("l", "Extra large with a very long description of it"),
                        new PhoneView.OptionRow("s", "Small")), false),
                new PhoneView.FieldRow("go", "submit", "Send the order to the shop and pay for it now", "", List.of(),
                        false),
                new PhoneView.FieldRow("where", "location", "", "Where to deliver", List.of(), false),
                new PhoneView.FieldRow("net", "signal", "", "net", List.of(), false),
                new PhoneView.FieldRow("goods", "item", "", "What you are selling", List.of(), false));
        var blocks = new ArrayList<PhoneView.BlockRow>();
        blocks.add(block("HEADING", "The Market of " + NAME, ""));
        blocks.add(block("TEXT", TEXT, ""));
        blocks.add(block("ITEM", WORD, "/next"));
        blocks.add(block("PREFORMATTED", "item        price   stock\nemerald        12      40", ""));
        blocks.add(new PhoneView.BlockRow("TABLE", List.of(), List.of(List.of("Item", "Price", "Stock"),
                List.of(NAME, "1234567", "40")), 0, List.of(), List.of(), List.of(), 0, 0));
        blocks.add(new PhoneView.BlockRow("RULE", List.of(), List.of(), 0, List.of(), List.of(), List.of(), 0, 0));
        blocks.add(new PhoneView.BlockRow("IMAGE", List.of(new PhoneView.SpanRow(TEXT, "")), List.of(), 0,
                List.of(), List.of(), List.of(), 0, 0));
        blocks.add(new PhoneView.BlockRow("IMAGE", List.of(), List.of(), 80, List.of("a".repeat(80)),
                List.of("0".repeat(80)), List.of("b".repeat(80)), 0, 0));
        for (int i = 0; i < fields.size(); i++) {
            blocks.add(new PhoneView.BlockRow("FIELD", List.of(), List.of(), 0, List.of(), List.of(), List.of(), 0, i));
        }
        var tabs = many(4, i -> new PhoneView.TabRow(i + 1, i == 3 ? "" : NAME + " catalogue",
                i == 3 ? "" : URL, i == 0));
        var recent = many(5, i -> new PhoneView.VisitRow(URL, "The Market of " + NAME));
        boolean failed = !error.isEmpty();
        return new PhoneView.WebRow(URL, "The Market of " + NAME, error, failed ? 502 : 200, loading, true, true,
                loading || failed ? List.of() : blocks, List.of(new PhoneView.FormRow(fields)), secure ? URL : "",
                List.of(new PhoneView.VoucherRow("Trust authority of " + NAME, NAME + " Trading Company", true),
                        new PhoneView.VoucherRow("Second authority " + WORD, "", false)),
                1, tabs, recent, "");
    }

    private static PhoneView.BlockRow block(String kind, String text, String link) {
        return new PhoneView.BlockRow(kind, List.of(new PhoneView.SpanRow(text, link)), List.of(), 0, List.of(),
                List.of(), List.of(), 0, 0);
    }

    static PhoneView.WebRow startPage(boolean full) {
        var tabs = List.of(new PhoneView.TabRow(1, "", "", false));
        return new PhoneView.WebRow("", "", "", 0, false, false, false, List.of(), List.of(), "", List.of(), 1, tabs,
                full ? many(5, i -> new PhoneView.VisitRow(URL, "The Market of " + NAME)) : List.of(), "");
    }

    static SetupView setup(String phase, String error) {
        boolean done = phase.equals("done");
        return new SetupView(PHONE, phase, HOST, DOMAIN, NAME, NUMBER,
                "99" + NUMBER, error, done ? "pending" : "",
                "search." + DOMAIN, "search." + DOMAIN, "suggested." + DOMAIN);
    }

    // ---- the pages which are sent on their own ----

    /** An icon of the largest size, in all sixteen colours. */
    static final String ICON = "0123456789abcdef\n".repeat(16);

    static AppsView apps(boolean full, boolean offer, boolean notices) {
        var apps = !full ? List.<AppsView.App>of() : many(16, i -> new AppsView.App("app" + i,
                i == 0 ? NAME : "App " + i, HOST, i % 3 == 0 ? ICON : "", i % 2 == 0, i == 2, i < 2 ? 128 : 0, i == 1));
        var list = !full || !notices ? List.<AppsView.Notice>of() : many(8, i -> new AppsView.Notice(i + 1, "app" + i,
                "Your order of autumn goods " + WORD, TEXT, "/orders", AT * 1000 + i));
        return new AppsView(apps, list, offer ? new AppsView.Offer(HOST, NAME, true, ICON, "store." + DOMAIN, false) : AppsView.Offer.NONE,
                full ? 128 : 0, "");
    }

    static AppsView appsProblem(String code) {
        var full = apps(true, false, true);
        return new AppsView(full.apps(), full.notices(), full.offer(), full.unread(), code);
    }

    static SimView sim(boolean inserted, boolean have, String state, String builtin, String problem) {
        return SimView.of(inserted, have, state, inserted && !state.equals("blank") ? NUMBER : "",
                inserted && !state.equals("blank") ? DOMAIN : "", inserted && !state.equals("blank")
                        ? "exchange." + DOMAIN : "", builtin, problem);
    }

    static SuggestView suggest(boolean full) {
        return full ? new SuggestView(URL, "search." + DOMAIN, "directory." + DOMAIN, "server." + DOMAIN, URL,
                "search." + DOMAIN) : SuggestView.EMPTY;
    }

    // ---- desk phone ----

    static DeskView desk(boolean manage, String number, String signup, PhoneView.CallRow call,
            CallViews.CallsRow calls, boolean full) {
        var recents = new Cell();
        recents.full = full;
        return new DeskView(POS, manage, !manage && call.present(), number, number.isEmpty() ? "" : DOMAIN,
                "exchange." + DOMAIN, number.isEmpty() ? "" : "account-of-" + NAME, !number.isEmpty(), true, IP,
                call, recents.view().recents(), full, signup, calls);
    }

    // ---- fax machine ----

    static FaxView fax(boolean full, String number, String signup, String problem, boolean reading) {
        return new FaxView(POS, true, number, number.isEmpty() ? "none" : "online", signup,
                full ? "printing" : "no_paper", full ? "Invoice " + WORD : "", full ? 12 : 0, problem, 0, full,
                full ? many(4, i -> new FaxView.Arrival(i + 1, ADDRESS, "Invoice " + WORD, 12, i == 0 ? 12 : 3, AT,
                        i % 2 == 0)) : List.of(),
                full ? many(5, i -> new FaxView.Outgoing(ADDRESS, "Invoice " + WORD, 12, AT,
                        List.of("sending", "delivered", "receipt", "no_fax", "busy").get(i))) : List.of(),
                full ? many(4, i -> new FaxView.Contact(i == 0 ? NAME : "Contact " + i, i == 0 ? ADDRESS : "55501" + i))
                        : List.of(),
                full ? List.of(ADDRESS, "5550199") : List.of(),
                reading ? List.of(TEXT + "\n" + TEXT + "\n" + WORD, "second page") : List.of());
    }

    // ---- device screens ----

    static Health health(Health.Level level, String sentence, boolean problems) {
        var list = !problems ? List.<Health.Problem>of() : List.of(
                new Health.Problem(Health.Msg.of("problem.no_dhcp", NAME, 12), Health.Fix.DHCP_ON, 0),
                new Health.Problem(Health.Msg.of("problem.port_off", NAME), Health.Fix.ENABLE_PORT, 1),
                new Health.Problem(Health.Msg.of("problem.conflict", NAME), Health.Fix.SHOW_PORTS, 2));
        return new Health(level, Health.Msg.of("health." + sentence, 128, IP), list);
    }

    private static DeviceRow device(int i) {
        var kind = DeviceRow.Kind.values()[i % DeviceRow.Kind.values().length];
        return new DeviceRow("02:00:00:00:00:" + (10 + i), i % 6, "192.168.100." + (100 + i), i % 2 == 0 ? NAME : "",
                i % 2 == 0 ? "" : "computer label " + NAME, kind, 1234567 + i, i == 0 ? "192.168.100.100" : "",
                i == 1, i != 2, i != 3, 123456789012L, 98765432109L);
    }

    static RouterView router(boolean full, boolean manage) {
        var attached = Attached.values();
        var ports = many(6, i -> new RouterView.Port(i, i % 2 == 0 ? NAME : "", full, i != 1, i % 2 == 0,
                "192.168." + (100 + i) + ".254/24", i % 2 == 0, "192.168.100.100", "192.168.100.199",
                "192.168.100.100", "192.168.100.199", full ? List.of(IP, "198.51.100.254") : List.of(),
                full ? attached[1 + i % (attached.length - 1)] : Attached.NOTHING, full ? 128 : 0, 123456789012L,
                98765432109L, 1234567890L, 1234567890L, full ? 123456L : 0));
        var rules = !full ? List.<RouterView.RuleRow>of() : many(10, i -> new RouterView.RuleRow(
                i % 2 == 0 ? "block" : "allow", i % 3 == 0 ? "" : "stream", "192.168.100.100/32", "203.0.113.0/24",
                i % 2 == 0 ? 1024 : 0, i % 2 == 0 ? 65535 : 0));
        var routes = !full ? List.<RouterView.Route>of() : many(10, i -> new RouterView.Route(
                "203.0." + (100 + i) + ".0/24", "192.168.100.254", i % 6, 65535,
                RouterView.RouteSource.values()[i % 3]));
        var neighbours = !full ? List.<RouterView.Neighbour>of() : many(4, i -> new RouterView.Neighbour(
                "0000000" + i + "-1111-2222-3333-444444444444", "192.168.100." + (1 + i), i % 2 == 0 ? NAME : "",
                i == 3 ? -1 : i, i % 2 == 0));
        var customers = !full ? List.<RouterView.Customer>of() : many(8, i -> new RouterView.Customer(
                device(i).id(), i % 2 == 0 ? NAME : "Basic", i % 2 == 0 ? NAME : "Basic", "192.168.100.100",
                i % 4 != 0 ? "active" : "ended", 1234567, 1234567, 9876543210L, 123456, i % 3 != 2, i == 5,
                123456789012L, i % 2 == 0));
        return new RouterView(POS, manage, 1, health(full ? Health.Level.ATTENTION : Health.Level.OFF,
                full ? "router_many" : "router_off", full), NAME, full ? NAME : "", ports,
                full ? many(12, Data::device) : List.of(), rules, routes, neighbours, full,
                "0123456789ab-0123456789ab-0123456789ab", full ? 12 : 0, full,
                new RouterView.Access(!full, full ? URL : "", full ? List.of(HOST, "203.0.113.0/24") : List.of()),
                customers, full ? new RouterView.Business(HOST, HOST, HOST, true, many(4, i -> new RouterView.Deal(
                        "0000000" + i + "-1111-2222-3333-444444444444", i % 2 == 0, 1234567, 9876543210L, i != 3,
                        i == 1 ? "suspended" : "active", 123456789012L))) : RouterView.Business.HIDDEN);
    }

    static SwitchView swtch(boolean full) {
        return new SwitchView(POS, full, 1, health(Health.Level.ONLINE, full ? "switch_many" : "switch_empty", full),
                NAME, many(6, i -> new SwitchView.Link(i,
                        full ? Attached.values()[1 + i % (Attached.values().length - 1)] : Attached.NOTHING)),
                full ? many(12, Data::device) : List.of(), 1234567890123L, 1234567890123L, full ? 123456 : 0,
                "0123456789ab-0123456789ab-0123456789ab", full);
    }

    /** The same router a moment later: only what it has carried is more. */
    static RouterView moved(RouterView v) {
        var ports = v.ports().stream().map(p -> new RouterView.Port(p.side(), p.name(), p.linked(), p.enabled(),
                p.auto(), p.address(), p.dhcp(), p.first(), p.last(), p.defaultFirst(), p.defaultLast(), p.dns(),
                p.attached(), p.devices(), p.rxBytes() + 5000, p.txBytes() + 3000, p.rxPackets() + 50,
                p.txPackets() + 30, p.drops())).toList();
        return new RouterView(v.pos(), v.manage(), v.revision(), v.health(), v.name(), v.owner(), ports, v.devices(),
                v.rules(), v.routes(), v.neighbours(), v.passwordSet(), v.deviceId(), v.otherNetworks(),
                v.namesReachable(), v.access(), v.customers(), v.business());
    }

    static SwitchView moved(SwitchView v) {
        return new SwitchView(v.pos(), v.manage(), v.revision(), v.health(), v.name(), v.links(), v.devices(),
                v.packets() + 50, v.bytes() + 5000, v.drops(), v.deviceId(), v.passwordSet());
    }

    static NicView nic(boolean full) {
        return new NicView(POS, full, 1, health(Health.Level.ONLINE, full ? "nic_online" : "nic_private", full), NAME,
                full ? 1234567 : -1, full ? "computer label " + NAME : "", full, full ? "trunkline0" : "", full,
                full ? "192.168.100.100/24" : "", full ? "192.168.100.254" : "",
                full ? List.of(IP, "198.51.100.254") : List.of(), full, !full, full,
                "0123456789ab-0123456789ab-0123456789ab");
    }

    static RadioView radio(boolean tower, boolean full) {
        return new RadioView(POS, true, 1, health(full ? Health.Level.ONLINE : Health.Level.ATTENTION,
                full ? "radio_many" : "radio_unwired", !full), tower ? SSID : SSID, tower, full,
                full ? DOMAIN : "", 1234, 12, 16, 64, full,
                full ? many(10, i -> new RadioView.Client("d" + i, i % 2 == 0 ? NAME : "phone " + i,
                        i % 2 == 0 ? 1234567 : -1, "192.168.100." + (100 + i), 1234)) : List.of(),
                full ? many(3, i -> new RadioView.Blocked("b" + i, NAME)) : List.of(),
                full ? many(5, i -> new RadioView.Nearby(String.valueOf(i + 1), 12, i == 0, 1234)) : List.of(),
                full ? many(4, i -> new RadioView.Linked(POS, 1234567,
                        List.of("north", "south", "east", "west").get(i))) : List.of(),
                full, "0123456789ab-0123456789ab-0123456789ab", tower && full,
                tower && full ? many(4, i -> new RadioView.LeaseRow(DOMAIN, 1234567, 9876543210L,
                        i == 1 ? "exhausted" : "active", 123456789012L)) : List.of());
    }

    static BackboneView backbone(boolean paired, boolean full) {
        return new BackboneView(POS, true, 1, health(Health.Level.ATTENTION,
                paired ? "backbone_linked" : "backbone_unpaired", false), NAME, true, paired, paired ? POS : null,
                paired ? "minecraft:the_nether" : "", paired, full,
                full ? BackboneView.Selected.OTHER : BackboneView.Selected.NONE,
                full ? many(8, i -> new BackboneView.Other("k" + i, POS, "minecraft:overworld", i % 2 == 0,
                        i % 2 == 0 ? POS : null, 12345678)) : List.of(),
                full, "0123456789ab-0123456789ab-0123456789ab");
    }

    static ServiceView.Registry registry(boolean full, boolean manage) {
        var found = !full ? List.<ServiceView.Found>of() : many(4, i -> new ServiceView.Found(HOST,
                ServiceView.Availability.values()[i], 12345678, IP, i == 1));
        var domains = !full ? List.<ServiceView.Domain>of()
                : many(8, i -> new ServiceView.Domain(DOMAIN, i == 0 ? -1 : 12345678, IP, 128, i < 4, i % 2 == 0));
        return new ServiceView.Registry(POS, manage, manage, 1, health(Health.Level.ONLINE, "router_one", false),
                full ? HOST : "", found, domains, domains, List.of("craft", "example-domain", "longer-ending"), full,
                "0123456789ab-0123456789ab-0123456789ab", full ? DOMAIN : "");
    }

    static ServiceView.Rack rack(boolean full) {
        return new ServiceView.Rack(POS, true, full, 1, health(Health.Level.ONLINE, "router_one", false), full, full,
                Health.Msg.of("health.router_many", 128), 1234567, 128, full ? 256 : -1, full ? 128 : -1,
                full ? 256 : -1, full ? 1024 : -1, full ? 4096 : -1,
                full ? List.of(new ServiceView.Kept("COMPUTER", 128, 100), new ServiceView.Kept("SWITCH", 64, 0),
                        new ServiceView.Kept("ACCESS_POINT", 32, 0)) : List.of(),
                "0123456789ab-0123456789ab-0123456789ab");
    }

    static ServiceView.Report report(boolean survey, boolean full) {
        var states = ServiceView.State.values();
        var steps = many(6, i -> new ServiceView.Step("plug",
                Health.Msg.of(List.of("step.here", "step.link", "step.computer", "step.address", "step.registry",
                        "step.exchange").get(i), NAME), states[i % states.length],
                Health.Msg.of("problem.no_dhcp", NAME, 12),
                i % 2 == 0 ? Health.Msg.of("problem.port_off", NAME) : new Health.Msg("", List.of())));
        var facts = many(4, i -> new ServiceView.Fact(Health.Msg.of("fact.hardware"),
                Health.Msg.of("step.here", WORD)));
        var networks = many(8, i -> new ServiceView.Network(i == 0 ? SSID : "Network " + i, 1234, 2048, i % 2 == 0,
                i % 3 == 0));
        return new ServiceView.Report(POS, true, 1, health(Health.Level.ATTENTION, "router_off", false), survey,
                NAME, survey ? List.of() : steps, survey ? List.of() : facts, full ? networks : List.of());
    }
}
