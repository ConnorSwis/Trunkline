package dev.trunkline.mod.gui.screen;

import static dev.trunkline.mod.gui.screen.Screens.Result.done;
import static dev.trunkline.mod.gui.screen.Screens.Result.refused;

import dev.trunkline.mod.block.DeviceSettings;
import dev.trunkline.mod.device.CableGuard;
import dev.trunkline.core.security.ComputerRights;
import dev.trunkline.core.nat.PortForward;
import dev.trunkline.core.engine.Proto;
import dev.trunkline.core.addr.Cidr;
import dev.trunkline.core.addr.DeviceId;
import dev.trunkline.core.addr.Ip4;
import dev.trunkline.core.firewall.Rule;
import dev.trunkline.core.graph.Face;
import dev.trunkline.core.graph.NodeKind;
import dev.trunkline.core.graph.NodePos;
import dev.trunkline.core.service.AccessRules;
import dev.trunkline.core.service.CustomerBook;
import dev.trunkline.core.router.PortConfig;
import dev.trunkline.core.router.Router;
import dev.trunkline.core.router.RouterState;
import dev.trunkline.mod.gui.Permissions;
import dev.trunkline.mod.net.LineStatus;
import dev.trunkline.mod.net.Managed;
import dev.trunkline.mod.net.NetworkService;
import dev.trunkline.core.router.Suggestions;
import dev.trunkline.core.router.Transit;
import dev.trunkline.core.engine.NetEngine;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Function;
import net.minecraft.core.BlockPos;

/** The state and the actions of the router screen. Server thread only; the caller has checked who may act. */
final class RouterScreen {
    private static final int MAX_DEVICES = 256;
    private static final int WEB_PORT = 80;
    private static final int DNS_PORT = 53;
    private static final int MAX_CUSTOMERS = 200;
    private static final long MINUTE = 60_000;

    private RouterScreen() {
    }

    private static String text(Object value) {
        return value == null ? "" : value.toString();
    }

    private static String side(int port) {
        return "@gui.trunkline.side." + Face.values()[port].name().toLowerCase(Locale.ROOT);
    }

    static RouterView view(NetworkService service, BlockPos block, NodePos pos, boolean manage,
            Function<NodePos, String> own) {
        var engine = service.engine();
        var router = engine.router(pos);
        var statuses = router.ports();
        var all = router.devices();
        var names = new java.util.HashMap<DeviceId, String>();
        var reservations = new java.util.HashMap<DeviceId, Ip4>();
        for (var record : router.records()) {
            if (!record.name().isEmpty()) names.put(record.device(), record.name());
            if (record.address() != null) reservations.put(record.device(), record.address());
        }
        var blocked = router.barred();
        var routes = router.routes();

        var ports = new ArrayList<RouterView.Port>();
        for (var status : statuses) {
            var config = status.config();
            var spec = engine.node(pos.offset(Face.values()[status.port()]));
            var attached = !status.linked() || spec == null ? Attached.NOTHING : SwitchScreen.attached(spec.kind());
            int count = (int) all.stream().filter(d -> d.attached() && d.port() == status.port()).count();
            var address = config.address();
            ports.add(new RouterView.Port(status.port(), router.portName(status.port()), status.linked(),
                    config.enabled(), config.auto(), manage ? text(address) : "", config.dhcp(),
                    manage ? text(config.rangeStart()) : "", manage ? text(config.rangeEnd()) : "",
                    manage && address != null ? defaults(address).firstLease().toString() : "",
                    manage && address != null ? defaults(address).lastLease().toString() : "",
                    manage ? config.dns().stream().map(Ip4::toString).toList() : List.of(), attached,
                    manage ? count : 0, manage ? status.rxBytes() : 0, manage ? status.txBytes() : 0,
                    manage ? status.rxPackets() : 0, manage ? status.txPackets() : 0, manage ? status.drops() : 0));
        }
        var health = health(warnings(engine, pos), health(router, statuses, all, engine.idleInterface(pos)));
        var owner = Permissions.owner(service, pos);
        var ownerName = owner == null ? "" : service.server().getProfileCache() == null ? ""
                : service.server().getProfileCache().get(owner).map(p -> p.getName()).orElse("");
        if (!manage) {
            return new RouterView(block, false, router.revision(), health, router.name(), ownerName, ports, List.of(),
                    List.of(), List.of(), List.of(), false, "", 0, false, RouterView.Access.HIDDEN, List.of(),
                    RouterView.Business.HIDDEN, tier(service, pos), RouterView.Internet.HIDDEN, List.of(), List.of());
        }

        // A house has its own row among the lines: a name or a block there does not make it a device that is away.
        var houses = houses(engine, router);
        var devices = all.stream().filter(d -> d.attached() || !houses.contains(d.id())).limit(MAX_DEVICES)
                .map(d -> SwitchScreen.row(service, d,
                names.getOrDefault(d.id(), ""), text(reservations.get(d.id())), blocked.contains(d.id()), own))
                .toList();
        var rules = router.firewall().stream().map(r -> new RouterView.RuleRow(r.allow() ? "allow" : "block", text(r.proto()),
                text(r.from()), text(r.to()), r.portLow(), r.portHigh())).toList();
        var routeRows = routes.stream().limit(256).map(r -> new RouterView.Route(r.prefix().toString(),
                text(r.gateway()), r.face(), r.metric(), RouterView.RouteSource.valueOf(r.source().name()))).toList();

        var trusted = router.trusted();
        var neighbours = new ArrayList<RouterView.Neighbour>();
        var seen = new java.util.HashSet<DeviceId>();
        for (var other : router.neighbours()) {
            if (!seen.add(other.id())) continue;
            neighbours.add(new RouterView.Neighbour(other.id().toString(), other.address().toString(),
                    otherName(service, other.id(), own), other.port(), trusted.contains(other.id())));
        }
        for (var id : trusted) {
            if (!seen.contains(id)) neighbours.add(new RouterView.Neighbour(id.toString(), "", "", -1, true));
        }

        long otherNetworks = routes.stream().filter(r -> r.source().name().equals("AUTO")
                && !r.prefix().contains(Ip4.REGISTRY)).map(r -> r.prefix()).distinct().count();
        boolean registry = routes.stream().anyMatch(r -> r.prefix().prefix() > 0 && r.prefix().contains(Ip4.REGISTRY))
                || all.stream().anyMatch(d -> d.node() == NodeKind.REGISTRY);
        return new RouterView(block, true, router.revision(), health, router.name(), ownerName, ports, devices, rules,
                routeRows, neighbours, engine.hasDevicePassword(pos), text(router.deviceId()), (int) otherNetworks,
                registry, access(router), customers(service, router, own), business(engine, router.deviceId()),
                tier(service, pos), internet(service, pos, router, own), computers(engine, router.deviceId()),
                links(engine, router.deviceId()), engine.approval(pos), SwitchScreen.waiting(service, pos, own),
                engine.approved(pos).size());
    }

    private static String tier(NetworkService service, NodePos pos) {
        var node = service.engine().node(pos);
        var tier = node == null ? "" : node.attribute(DeviceSettings.TIER);
        return tier.isEmpty() ? "standard" : tier;
    }

    private static RouterView.Internet internet(NetworkService service, NodePos pos, Router router,
            Function<NodePos, String> names) {
        var engine = service.engine();
        var node = engine.node(pos);
        var set = node == null ? "" : node.attribute(DeviceSettings.WAN);
        var asn = node == null ? "" : node.attribute(DeviceSettings.ASN);
        return engine.locked(() -> {
            var role = router.role().name().toLowerCase(Locale.ROOT);
            var wan = router.wan();
            var forwards = router.forwards().stream().limit(64).map(f -> new RouterView.Forward(
                    f.proto().name().toLowerCase(Locale.ROOT), f.first(), f.last(), f.to().toString(), f.toPort(),
                    f.name())).toList();
            var providerName = "";
            if (asn.matches("[0-9]{1,10}")) {
                var provider = engine.registry().providers().byAsn(Long.parseLong(asn));
                var owner = node == null ? "" : node.attribute(DeviceSettings.OWNER);
                if (provider != null && provider.player().equals(owner)) providerName = provider.name();
            }
            var uplink = new ArrayList<RouterView.Customer>();
            if (role.equals("home")) {
                var own = LineStatus.read(engine, pos);
                if (!own.address().isEmpty() && !own.provider().isEmpty()) {
                    // Whose network this house is on, by the player's name.
                    var whose = LineStatus.providerOwner(engine, own.line());
                    var player = whose.isEmpty() ? "" : CableGuard.name(service.server(), whose);
                    providerName = player.isEmpty() ? own.provider() : own.provider() + " (" + player + ")";
                    uplink.add(new RouterView.Customer(own.line(), own.name().isEmpty() ? own.provider() : own.name(),
                            "", own.address(), own.state() == LineStatus.State.ACTIVE ? "active" : "closed",
                            own.downRate(), own.upRate(), own.remaining(), minutes(own.until(), engine.wallClock()),
                            true, false, own.used(), true));
                }
            }
            return new RouterView.Internet(role, wan.state(), wan.port(), text(wan.address()),
                    set.matches("[0-5]") ? Integer.parseInt(set) : -1, router.natSize(), router.natLimit(),
                    router.tier().forwards, forwards, asn, providerName, uplink);
        });
    }

    private static List<RouterView.ComputerRow> computers(NetEngine engine, DeviceId id) {
        return engine.locked(() -> {
            var out = new ArrayList<RouterView.ComputerRow>();
            for (var entry : engine.rights().requests(id)) out.add(computer(entry, true));
            for (var entry : engine.rights().entries(id)) out.add(computer(entry, false));
            return out;
        });
    }

    private static RouterView.ComputerRow computer(ComputerRights.Entry entry, boolean asking) {
        return new RouterView.ComputerRow(entry.computer(), entry.label(),
                entry.rights().contains(ComputerRights.LINES), entry.rights().contains(ComputerRights.ROUTES),
                entry.rights().contains(ComputerRights.SETTINGS), asking);
    }

    private static List<RouterView.LinkRow> links(NetEngine engine, DeviceId id) {
        return engine.locked(() -> engine.links(id).stream().limit(32).map(link -> {
            var out = link.out();
            var in = link.in();
            return new RouterView.LinkRow(link.port(), link.neighbour(), link.up(), link.limit(),
                    (out == null ? 0 : out.bytesPerSecond()) + (in == null ? 0 : in.bytesPerSecond()),
                    Math.max(out == null ? 0 : out.queueUs(), in == null ? 0 : in.queueUs()),
                    (out == null ? 0 : out.drops()) + (in == null ? 0 : in.drops()));
        }).toList());
    }

    private static RouterView.Business business(NetEngine engine, DeviceId id) {
        return engine.locked(() -> {
            var transit = engine.transit();
            var suggestion = engine.suggestions().of(id);
            var deals = new ArrayList<RouterView.Deal>();
            for (var a : transit.sold(id)) deals.add(deal(a, a.buyer(), true));
            for (var a : transit.bought(id)) deals.add(deal(a, a.seller(), false));
            return new RouterView.Business(suggestion.home(), suggestion.search(), suggestion.directory(),
                    transit.policy(id) == Transit.Policy.AGREEMENTS,
                    List.copyOf(deals.subList(0, Math.min(deals.size(), 64))));
        });
    }

    private static RouterView.Deal deal(Transit.Agreement a, DeviceId other, boolean selling) {
        return new RouterView.Deal(other.toString(), selling, a.terms().rate(), a.terms().bytes(), a.accepted(),
                a.state().name().toLowerCase(Locale.ROOT), a.up() + a.down());
    }

    private static RouterView.Access access(Router router) {
        var rules = router.rules();
        return new RouterView.Access(rules.open(), text(rules.portal()), rules.free().stream()
                .map(range -> range.prefix() == 32 ? range.address().toString() : range.toString()).toList());
    }

    /** Minutes until {@code ends}, or -1 for never. */
    private static long minutes(long ends, long now) {
        return ends == 0 ? -1 : Math.max(0, (ends - now + MINUTE - 1) / MINUTE);
    }

    /** The home routers which are customers of this one now. */
    private static java.util.Set<DeviceId> houses(NetEngine engine, Router router) {
        return engine.locked(() -> engine.lines().sessions(router.deviceId()).stream()
                .filter(s -> s.kind().equals("home")).map(s -> s.customer())
                .collect(java.util.stream.Collectors.toSet()));
    }

    /**
     * Houses, phones and devices alike: those with a record first, then the customers on a provider cable and the
     * devices here which moved something.
     */
    private static List<RouterView.Customer> customers(NetworkService service, Router router,
            Function<NodePos, String> own) {
        var engine = service.engine();
        return engine.locked(() -> {
            var positions = new java.util.HashMap<DeviceId, NodePos>();
            for (var at : engine.routerPositions()) positions.put(engine.deviceId(at), at);
            var sessions = new java.util.HashMap<DeviceId, dev.trunkline.core.line.LineSession>();
            for (var session : engine.lines().sessions(router.deviceId())) sessions.put(session.customer(), session);
            var here = new java.util.HashMap<DeviceId, Router.Device>();
            for (var device : router.devices()) if (device.attached()) here.put(device.id(), device);
            var ids = new java.util.LinkedHashSet<DeviceId>();
            router.records().forEach(record -> ids.add(record.device()));
            ids.addAll(new java.util.TreeSet<>(sessions.keySet()));
            new java.util.TreeSet<>(here.keySet()).stream().filter(id -> router.record(id) != null)
                    .forEach(ids::add);
            long wall = engine.wallClock();
            return ids.stream().limit(MAX_CUSTOMERS).map(id -> {
                var record = router.record(id);
                var session = sessions.get(id);
                var device = here.get(id);
                var given = record == null ? "" : record.name();
                var name = given;
                var at = positions.get(id);
                if (name.isEmpty() && at != null) name = own.apply(at);
                if (name.isEmpty() && at != null) name = SwitchScreen.ownerName(service, at);
                if (name.isEmpty()) {
                    var cells = dev.trunkline.mod.cell.CellService.current();
                    var holder = cells == null ? null : cells.holder(id);
                    if (holder != null) name = holder;
                }
                if (name.isEmpty() && device != null) {
                    name = SwitchScreen.row(service, device, "", "", false, own).label();
                }
                if (name.isEmpty()) name = id.toString().substring(Math.max(0, id.toString().length() - 8));
                var address = session != null ? session.address().toString()
                        : device != null ? text(device.address()) : "";
                boolean service_ = record != null && record.service();
                return new RouterView.Customer(id.toString(), name, given, address, router.status(id).word(),
                        service_ ? record.down() : 0, service_ ? record.up() : 0, service_ ? record.bytes() : -1,
                        service_ ? minutes(record.ends(), wall) : -1, service_,
                        record != null && record.blocked() || router.barred().contains(id),
                        record == null ? 0 : record.usedDown() + record.usedUp(),
                        session != null || device != null);
            }).toList();
        });
    }

    /**
     * The name and the service of one customer. {@code rate}, {@code bytes} and {@code minutes} -2 keep what there
     * is; without {@code service} it is taken away. Only what differs is changed.
     */
    private static void saveCustomer(NetworkService service, Router router, DeviceId id, String name,
            CustomerBook.Change change, long minutes) {
        if (minutes > 10L * 366 * 24 * 60) throw new IllegalArgumentException("too long");
        service.engine().locked(() -> {
            var old = router.record(id);
            if (old == null && !known(router, id) && !houses(service.engine(), router).contains(id)) {
                throw new dev.trunkline.core.engine.NetException("not_found", "that device is gone");
            }
            if (old == null || !old.name().equals(name)) change.name(name);
            if (minutes >= 0) change.ends(minutes == 0 ? 0 : service.engine().wallClock() + minutes * MINUTE);
            router.change(id, change);
            return null;
        });
    }

    /** The name of a neighbouring router, if it has one and the reader may know it. */
    private static String otherName(NetworkService service, DeviceId id, Function<NodePos, String> own) {
        var engine = service.engine();
        for (var spec : engine.routerPositions()) {
            if (id.equals(engine.deviceId(spec))) return own.apply(spec);
        }
        return "";
    }

    /** The configuration with the usual address range, for showing what "usual" is. */
    private static PortConfig defaults(Cidr address) {
        return new PortConfig(address, false, true, null, null, List.of(), true);
    }

    /** Another provider on a cable, and a second router giving out addresses; nothing to press. */
    private static List<Health.Problem> warnings(NetEngine engine, NodePos pos) {
        var out = new ArrayList<Health.Problem>(2);
        var taken = engine.providerTaken(pos);
        if (taken != null) {
            out.add(new Health.Problem(Health.Msg.of("problem.provider_taken", side(taken.side())), Health.Fix.NONE,
                    taken.side()));
        }
        var second = engine.secondAddressGiver(pos);
        if (second != null) {
            var other = second.other();
            out.add(new Health.Problem(second.sameOwner()
                    ? Health.Msg.of("problem.two_dhcp_own",
                            second.name().isEmpty() ? "@block.trunkline.router" : second.name(),
                            other.x() + " " + other.y() + " " + other.z())
                    : Health.Msg.of("problem.two_dhcp"), Health.Fix.NONE, second.side()));
        }
        return out;
    }

    /** The warnings come first: they often explain what follows. */
    private static Health health(List<Health.Problem> warnings, Health rest) {
        if (warnings.isEmpty()) return rest;
        var problems = new ArrayList<>(warnings);
        problems.addAll(rest.problems());
        return new Health(rest.level() == Health.Level.OFF ? Health.Level.OFF : Health.Level.ATTENTION,
                warnings.getFirst().text(), List.copyOf(problems));
    }

    private static Health health(Router router, List<Router.PortStatus> ports, List<Router.Device> devices,
            boolean idle) {
        var problems = new ArrayList<Health.Problem>();
        boolean anyLinked = false;
        for (var port : ports) {
            var config = port.config();
            int i = port.port();
            if (!port.linked()) continue;
            anyLinked = true;
            if (!config.enabled()) {
                problems.add(new Health.Problem(Health.Msg.of("problem.port_off", side(i)), Health.Fix.ENABLE_PORT, i));
            } else if (router.conflicted(i)) {
                problems.add(new Health.Problem(Health.Msg.of("problem.conflict", side(i)), Health.Fix.AUTO_ADDRESS, i));
            } else if (config.address() == null && i != router.wan().port()) {
                problems.add(new Health.Problem(Health.Msg.of("problem.no_address", side(i)), Health.Fix.SHOW_PORTS, i));
            } else if (!config.dhcp()) {
                long waiting = devices.stream()
                        .filter(d -> d.attached() && d.port() == i && d.address() == null).count();
                if (waiting > 0) {
                    problems.add(new Health.Problem(Health.Msg.of("problem.no_dhcp", side(i), waiting),
                            Health.Fix.DHCP_ON, i));
                }
            }
        }
        if (ports.stream().noneMatch(p -> p.config().enabled())) {
            return new Health(Health.Level.OFF, Health.Msg.of("health.router_off"),
                    List.of(new Health.Problem(Health.Msg.of("problem.all_off"), Health.Fix.ENABLE_ALL, -1)));
        }
        if (!anyLinked) {
            problems.add(new Health.Problem(Health.Msg.of("problem.nothing"), Health.Fix.SHOW_HELP, -1));
        }
        if (!problems.isEmpty()) {
            return new Health(Health.Level.ATTENTION, problems.getFirst().text(), List.copyOf(problems));
        }
        long here = devices.stream().filter(Router.Device::attached).count();
        var sentence = here == 0 ? Health.Msg.of(idle ? "health.computer_off" : "health.router_empty")
                : here == 1 ? Health.Msg.of("health.router_one") : Health.Msg.of("health.router_many", here);
        return new Health(Health.Level.ONLINE, sentence, List.of());
    }

    // ---- actions ----

    /**
     * What the home password of a managed router allows: the home side. Anything not listed here needs management.
     */
    static boolean homeMay(NetworkService service, NodePos pos, ScreenAction action) {
        int wan = service.engine().router(pos).wan().port();
        return switch (action) {
            case ScreenAction.SavePort save -> save.side() != wan;
            case ScreenAction.ResetPort reset -> reset.side() != wan;
            case ScreenAction.SaveDevice ignored -> true;
            case ScreenAction.BlockDevice ignored -> true;
            case ScreenAction.ForgetDevice ignored -> true;
            case ScreenAction.RestoreDevice ignored -> true;
            case ScreenAction.AddRule ignored -> true;
            case ScreenAction.EditRule ignored -> true;
            case ScreenAction.DeleteRule ignored -> true;
            case ScreenAction.MoveRule ignored -> true;
            case ScreenAction.WebOnly ignored -> true;
            case ScreenAction.AddForward ignored -> true;
            case ScreenAction.RemoveForward ignored -> true;
            case ScreenAction.SetApproval ignored -> true;
            case ScreenAction.ApproveDevice ignored -> true;
            case ScreenAction.RefuseDevice ignored -> true;
            case ScreenAction.SetHomePassword ignored -> true;
            default -> false;
        };
    }

    /**
     * The screen of a managed router for whoever typed its home password: the home side, and nothing of the
     * provider's. The internet side shows that it is there and no more.
     */
    static RouterView homeView(NetworkService service, BlockPos block, NodePos pos, Function<NodePos, String> own) {
        var full = view(service, block, pos, true, own);
        int wan = full.internet().wanSide();
        var ports = full.ports().stream().map(port -> port.side() != wan ? port
                : new RouterView.Port(port.side(), "", port.linked(), port.enabled(), port.auto(), "", false, "", "",
                        "", "", List.of(), dev.trunkline.mod.gui.screen.Attached.CABLE, 0, 0, 0, 0, 0, 0)).toList();
        var home = service.engine().router(pos).devices().stream().filter(d -> d.port() != wan)
                .map(d -> d.id().toString()).collect(java.util.stream.Collectors.toSet());
        var devices = full.devices().stream().filter(row -> home.contains(row.id())).toList();
        var problems = full.health().problems().stream().filter(p -> p.port() != wan
                && p.fix() != Health.Fix.ENABLE_ALL && p.fix() != Health.Fix.SHOW_PORTS).toList();
        var health = problems.size() == full.health().problems().size() ? full.health()
                : problems.isEmpty() ? new Health(Health.Level.ONLINE, Health.Msg.of("health.router_many",
                        (long) devices.size()), List.of())
                        : new Health(Health.Level.ATTENTION, problems.getFirst().text(), problems);
        var internet = full.internet();
        return new RouterView(block, true, full.revision(), health, full.name(), full.owner(), ports, devices,
                full.rules(), List.of(), List.of(), false, "", 0, full.namesReachable(), RouterView.Access.HIDDEN,
                List.of(), RouterView.Business.HIDDEN, full.tier(),
                new RouterView.Internet(internet.role(), internet.state(), internet.wanSide(), internet.address(),
                        internet.wanSet(), internet.mappings(), internet.limit(), internet.forwardLimit(),
                        internet.forwards(), "", internet.providerName(), internet.uplink()),
                List.of(), List.of(), full.approval(), full.waiting(), full.approved());
    }

    static Screens.Result act(NetworkService service, NodePos pos, ScreenAction action) {
        var engine = service.engine();
        var router = engine.router(pos);
        return switch (action) {
            case ScreenAction.Wireless ignored -> refused("invalid");
            // The cable tap's and the relay's screens.
            case ScreenAction.TapStart ignored -> refused("invalid");
            case ScreenAction.TapStop ignored -> refused("invalid");
            case ScreenAction.RelayShowKey ignored -> refused("invalid");
            case ScreenAction.RelayHideKey ignored -> refused("invalid");
            case ScreenAction.RelayNewKey ignored -> refused("invalid");
            case ScreenAction.RelayAttached ignored -> refused("invalid");
            case ScreenAction.RelayOutput ignored -> refused("invalid");
            case ScreenAction.SetRole set -> {
                if (!java.util.Set.of("home", "routed", "access", "border").contains(set.role()) || set.wan() < -1
                        || set.wan() > 5) {
                    yield refused("invalid");
                }
                service.changeSettings(pos, java.util.Map.of(DeviceSettings.ROLE, set.role(), DeviceSettings.WAN,
                        set.wan() < 0 ? "auto" : Integer.toString(set.wan())));
                yield done("saved");
            }
            case ScreenAction.AddForward add -> {
                var proto = add.proto().equals("stream") ? Proto.STREAM : add.proto().equals("datagram")
                        ? Proto.DATAGRAM : null;
                if (proto == null) yield refused("invalid");
                var forward = new PortForward(proto, add.first(), add.last(), Ip4.parse(add.to()), add.toPort(),
                        add.name());
                engine.locked(() -> {
                    var forwards = new ArrayList<>(router.forwards());
                    forwards.add(forward);
                    router.setForwards(forwards);
                    return null;
                });
                service.settingsChanged();
                yield done("saved");
            }
            case ScreenAction.RemoveForward remove -> {
                boolean removed = engine.locked(() -> {
                    var forwards = new ArrayList<>(router.forwards());
                    if (!forwards.removeIf(f -> f.first() == remove.first()
                            && f.proto().name().equalsIgnoreCase(remove.proto()))) return false;
                    router.setForwards(forwards);
                    return true;
                });
                if (!removed) yield refused("gone");
                service.settingsChanged();
                yield done("deleted");
            }
            case ScreenAction.SetProvider set -> {
                var text = set.asn().strip();
                if (!text.isEmpty() && !text.matches("[0-9]{1,10}")) yield refused("invalid");
                service.setProvider(pos, text.isEmpty() ? null : Long.parseLong(text));
                yield done("saved");
            }
            case ScreenAction.Answer answer -> RouterChanges.answer(service, pos, answer.computer(), answer.allow())
                    ? done("saved") : refused("gone");
            case ScreenAction.RemoveComputer remove -> {
                RouterChanges.removeComputer(service, pos, remove.computer());
                yield done("deleted");
            }
            case ScreenAction.SetName set -> {
                router.setName(set.name());
                yield done("saved");
            }
            case ScreenAction.SavePort save -> {
                savePort(service, pos, router, save);
                yield done("saved");
            }
            case ScreenAction.ResetPort reset -> {
                checkSide(reset.side());
                RouterChanges.resetPort(service, pos, reset.side());
                yield done("reset");
            }
            case ScreenAction.EnableAll ignored -> {
                engine.locked(() -> {
                    for (var status : router.ports()) {
                        var c = status.config();
                        router.setPort(status.port(), new PortConfig(c.address(), c.auto(), c.dhcp(), c.rangeStart(),
                                c.rangeEnd(), c.dns(), true));
                    }
                    return null;
                });
                yield done("saved");
            }
            case ScreenAction.AddRule add -> {
                var rules = new ArrayList<>(router.firewall());
                if (rules.size() >= dev.trunkline.core.firewall.Firewall.MAX_RULES) yield refused("too_many_rules");
                int at = add.index() < 0 || add.index() > rules.size() ? rules.size() : add.index();
                rules.add(at, rule(add.rule()));
                router.setFirewall(rules);
                yield done("saved");
            }
            case ScreenAction.EditRule edit -> {
                var rules = new ArrayList<>(router.firewall());
                if (edit.index() < 0 || edit.index() >= rules.size()) yield refused("gone");
                rules.set(edit.index(), rule(edit.rule()));
                router.setFirewall(rules);
                yield done("saved");
            }
            case ScreenAction.DeleteRule delete -> {
                var rules = new ArrayList<>(router.firewall());
                if (delete.index() < 0 || delete.index() >= rules.size()) yield refused("gone");
                rules.remove(delete.index());
                router.setFirewall(rules);
                yield done("deleted");
            }
            case ScreenAction.MoveRule move -> {
                var rules = new ArrayList<>(router.firewall());
                if (move.from() < 0 || move.from() >= rules.size() || move.to() < 0 || move.to() >= rules.size()) {
                    yield refused("gone");
                }
                rules.add(move.to(), rules.remove(move.from()));
                router.setFirewall(rules);
                yield done("moved");
            }
            case ScreenAction.WebOnly web -> {
                var from = cidr(web.from());
                var rules = new ArrayList<>(router.firewall());
                if (rules.size() + 3 > dev.trunkline.core.firewall.Firewall.MAX_RULES) yield refused("too_many_rules");
                rules.add(new Rule(true, "stream", from, null, WEB_PORT, WEB_PORT));
                rules.add(new Rule(true, "datagram", from, null, DNS_PORT, DNS_PORT));
                rules.add(new Rule(false, null, from, null, 0, 0));
                router.setFirewall(rules);
                yield done("saved");
            }
            case ScreenAction.SaveRoute save -> {
                saveRoute(service, router, save);
                yield done("saved");
            }
            case ScreenAction.DeleteRoute delete -> {
                router.removeRoute(Cidr.parse(delete.prefix()));
                yield done("deleted");
            }
            case ScreenAction.SaveDevice save -> {
                var id = DeviceId.parse(save.id());
                if (!known(router, id)) yield refused("gone");
                RouterChanges.saveDevice(service, pos, id, save.name(), save.reserved(), null);
                yield done("saved");
            }
            case ScreenAction.BlockDevice block -> {
                var id = DeviceId.parse(block.id());
                if (router.record(id) == null && !known(router, id) && !houses(engine, router).contains(id)) {
                    yield refused("gone");
                }
                router.change(id, new CustomerBook.Change().blocked(block.blocked()));
                yield done(block.blocked() ? "blocked" : "unblocked");
            }
            case ScreenAction.ForgetDevice forget -> {
                var id = DeviceId.parse(forget.id());
                if (!known(router, id)) yield refused("gone");
                RouterChanges.forgetDevice(service, pos, id);
                yield done("deleted");
            }
            case ScreenAction.RestoreDevice restore -> {
                RouterChanges.saveDevice(service, pos, DeviceId.parse(restore.id()), restore.name(),
                        restore.reserved(), restore.blocked());
                yield done("saved");
            }
            case ScreenAction.SaveCustomer save -> {
                var change = new CustomerBook.Change();
                if (!save.service()) {
                    change.noService();
                } else {
                    if (save.rate() != -2) change.down(save.rate()).up(save.rate());
                    if (save.bytes() != -2) change.bytes(save.bytes());
                }
                saveCustomer(service, router, DeviceId.parse(save.id()), save.name(), change,
                        save.service() ? save.minutes() : -2);
                yield done("saved");
            }
            case ScreenAction.RestoreCustomer restore -> {
                var change = new CustomerBook.Change().down(restore.down()).up(restore.up()).bytes(restore.bytes());
                saveCustomer(service, router, DeviceId.parse(restore.id()), restore.name(), change,
                        Math.max(0, restore.minutes()));
                yield done("saved");
            }
            case ScreenAction.SetAccessRules set -> {
                var free = set.free().stream().map(RouterScreen::cidr).toList();
                if (free.stream().anyMatch(java.util.Objects::isNull)) throw new IllegalArgumentException("empty");
                router.setRules(new AccessRules(set.open(), set.portal(), free));
                yield done("saved");
            }
            case ScreenAction.Trust trust -> {
                router.trust(DeviceId.parse(trust.router()), trust.trusted());
                yield done("saved");
            }
            case ScreenAction.SetManaged set -> {
                Managed.set(service, pos, set.on(), set.password());
                yield done("saved");
            }
            case ScreenAction.SetHomePassword set -> {
                if (!engine.managed(pos)) yield refused("invalid");
                // Only whoever manages is told that it is the device password: see Managed.setHomePassword.
                Managed.setHomePassword(service, pos, set.password(), false);
                yield done("password_set");
            }
            case ScreenAction.SetPassword set -> {
                Managed.setDevicePassword(service, pos, set.password());
                yield done(set.password().isEmpty() ? "password_removed" : "password_set");
            }
            case ScreenAction.SetSuggestions set -> {
                engine.locked(() -> {
                    engine.suggestions().set(router.deviceId(), new Suggestions.Suggestion(set.home().strip(),
                            set.search().strip(), set.directory().strip()));
                    return null;
                });
                yield done("saved");
            }
            case ScreenAction.OfferTransit offer -> {
                var other = DeviceId.parse(offer.router());
                // Changing the offer keeps what the computer set: its name, end and destinations.
                router.sell(other, new Router.Sale(null, offer.rate(), offer.allowance(), null, null, 0, 0),
                        CustomerBook.Options.NONE);
                yield done("saved");
            }
            case ScreenAction.ChangeTransit change -> {
                var other = DeviceId.parse(change.router());
                engine.locked(() -> {
                    var transit = engine.transit();
                    var id = router.deviceId();
                    switch (change.step()) {
                        case SUSPEND -> transit.suspend(id, other, true);
                        case RESUME -> transit.suspend(id, other, false);
                        case REMOVE -> transit.remove(id, other);
                        case ACCEPT -> transit.accept(id, other, true);
                        case DECLINE -> transit.accept(id, other, false);
                    }
                    return null;
                });
                yield done("saved");
            }
            case ScreenAction.SetTransitPolicy set -> {
                engine.locked(() -> {
                    engine.transit().setPolicy(router.deviceId(),
                            set.agreementsOnly() ? Transit.Policy.AGREEMENTS : Transit.Policy.DEFAULT);
                    return null;
                });
                yield done("saved");
            }
            case ScreenAction.SetAccess ignored -> refused("invalid");
            case ScreenAction.SetLease ignored -> refused("invalid");
            case ScreenAction.ChangeLease ignored -> refused("invalid");
            case ScreenAction.LockNow ignored -> refused("invalid");
            case ScreenAction.SetApproval set -> SwitchScreen.approval(service, pos, set);
            case ScreenAction.ApproveDevice approve -> SwitchScreen.approval(service, pos, approve);
            case ScreenAction.RefuseDevice refuse -> SwitchScreen.approval(service, pos, refuse);
            case ScreenAction.Close ignored -> refused("invalid");
        };
    }

    private static boolean known(Router router, DeviceId id) {
        return router.devices().stream().anyMatch(d -> d.id().equals(id));
    }

    private static void checkSide(int side) {
        if (side < 0 || side >= RouterState.PORTS) throw new IllegalArgumentException("no such side");
    }

    private static void savePort(NetworkService service, NodePos pos, Router router, ScreenAction.SavePort save) {
        checkSide(save.side());
        var name = RouterState.checkName(save.name());
        if (save.first().isEmpty() != save.last().isEmpty()) throw new IllegalArgumentException("half a range");
        if (save.dns().size() > 4) throw new IllegalArgumentException("too many DNS servers");
        var dns = save.dns().stream().map(Ip4::parse).toList();
        var first = save.first().isEmpty() ? null : Ip4.parse(save.first());
        var last = save.last().isEmpty() ? null : Ip4.parse(save.last());
        service.engine().locked(() -> {
            var old = router.ports().get(save.side()).config();
            Cidr address;
            if (!save.auto()) address = Cidr.parse(save.address());
            else address = old.auto() ? old.address() : null;
            router.setPort(save.side(),
                    new PortConfig(address, save.auto(), save.dhcp(), first, last, dns, save.enabled()));
            router.setPortName(save.side(), name);
            return null;
        });
    }

    private static Cidr cidr(String text) {
        if (text.isEmpty()) return null;
        return text.indexOf('/') < 0 ? new Cidr(Ip4.parse(text), 32) : Cidr.parse(text);
    }

    private static Rule rule(RouterView.RuleRow row) {
        if (!row.action().equals("allow") && !row.action().equals("block")) {
            throw new IllegalArgumentException("no action chosen");
        }
        return new Rule(row.action().equals("allow"), row.proto().isEmpty() ? null : row.proto(), cidr(row.from()), cidr(row.to()),
                row.portLow(), row.portHigh());
    }

    private static void saveRoute(NetworkService service, Router router, ScreenAction.SaveRoute save) {
        var prefix = Cidr.parse(save.prefix()).canonical();
        var via = Ip4.parse(save.via());
        service.engine().locked(() -> {
            if (save.old().isEmpty()) {
                router.addRoute(prefix, via, save.metric());
                return null;
            }
            var old = Cidr.parse(save.old()).canonical();
            var before = router.routes().stream()
                    .filter(r -> r.source().name().equals("STATIC") && r.prefix().equals(old)).findFirst()
                    .orElseThrow(() -> new dev.trunkline.core.engine.NetException("not_found", "no such route"));
            router.removeRoute(old);
            try {
                router.addRoute(prefix, via, save.metric());
            } catch (RuntimeException e) {
                router.addRoute(old, before.gateway(), before.metric());
                throw e;
            }
            return null;
        });
    }
}
