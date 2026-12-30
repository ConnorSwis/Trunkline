package dev.trunkline.mod.gui.services;

import static dev.trunkline.mod.gui.services.ServiceScreens.Result.done;
import static dev.trunkline.mod.gui.services.ServiceScreens.Result.refused;

import dev.trunkline.core.addr.Cidr;
import dev.trunkline.core.graph.NodePos;
import dev.trunkline.core.registry.DnsNames;
import dev.trunkline.core.registry.RootRegistry;
import dev.trunkline.mod.gui.Permissions;
import dev.trunkline.mod.gui.screen.Health;
import dev.trunkline.mod.net.NetworkService;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import net.minecraft.server.level.ServerPlayer;

/**
 * The registry node's screen. A name belongs to the key on the computer which registered it, so the screen cannot
 * act for an owner: it shows what there is and how to do the rest. Operators may delete a name.
 */
final class RegistryScreen {
    static final int MAX_ROWS = 200;
    static final int MAX_QUERY = 64;

    private RegistryScreen() {
    }

    private static ServiceView.Domain row(RootRegistry.Listing listing, String me) {
        return new ServiceView.Domain(listing.name(), listing.secondsLeft(), listing.address(), listing.records(),
                listing.player().equals(me), listing.delegated());
    }

    private static List<ServiceView.Found> find(String query, List<RootRegistry.Listing> all, List<String> endings,
            String me) {
        if (query.isEmpty()) return List.of();
        if (!DnsNames.isHostName(query)) {
            return List.of(new ServiceView.Found(query, ServiceView.Availability.BAD_NAME, 0, "", false));
        }
        // A bare word is tried with every ending.
        var names = query.indexOf('.') < 0 && !endings.contains(query)
                ? endings.stream().limit(8).map(e -> query + "." + e).toList() : List.of(query);
        var out = new ArrayList<ServiceView.Found>();
        for (var name : names) {
            var taken = all.stream().filter(l -> l.name().equals(name)).findFirst().orElse(null);
            if (taken != null) {
                out.add(new ServiceView.Found(name, ServiceView.Availability.TAKEN, taken.secondsLeft(),
                        taken.address(), taken.player().equals(me)));
                continue;
            }
            var labels = name.split("\\.");
            boolean registrable = labels.length == 2
                    && (endings.contains(labels[1]) || all.stream().anyMatch(l -> l.name().equals(labels[1])));
            out.add(new ServiceView.Found(name, registrable ? ServiceView.Availability.FREE
                    : ServiceView.Availability.BAD_ENDING, 0, "", false));
        }
        return out;
    }

    /** As many blocks as fit on one line, and how many more there are. */
    private static String blocks(List<Cidr> prefixes) {
        var out = new StringBuilder();
        int shown = 0;
        for (var prefix : prefixes) {
            if (shown == 4) break;
            out.append(shown++ == 0 ? "" : ", ").append(prefix);
        }
        if (prefixes.size() > shown) out.append(" +").append(prefixes.size() - shown);
        return out.toString();
    }

    static ServiceView.Registry view(NetworkService service, ServerPlayer player, ServiceScreens.Session session,
            NodePos node) {
        var engine = service.engine();
        boolean manage = Permissions.canManage(service, player, node);
        boolean operator = player.hasPermissions(2);
        var me = player.getUUID().toString();
        var all = engine.locked(() -> engine.registry().listings(engine.now()));
        var endings = engine.locked(() -> List.copyOf(engine.registry().tlds));
        boolean linked = engine.node(node) != null
                && engine.diagnoseDevice(node).stream().allMatch(c -> c.ok() || !c.name().equals("link"));
        var health = !linked
                ? new Health(Health.Level.ATTENTION, Health.Msg.of("registry.health.unlinked"),
                        List.of(new Health.Problem(Health.Msg.of("registry.problem.unlinked"), Health.Fix.SHOW_HELP,
                                -1)))
                : new Health(Health.Level.ONLINE, Health.Msg.of("registry.health.ok"), List.of());
        var mine = all.stream().filter(l -> l.player().equals(me)).limit(MAX_ROWS).map(l -> row(l, me)).toList();
        var others = !operator ? List.<ServiceView.Domain>of()
                : all.stream().filter(l -> !l.player().equals(me)).limit(MAX_ROWS).map(l -> row(l, me)).toList();
        var id = manage ? engine.deviceId(node) : null;
        // Of what may be changed here: which names exist and whose they are.
        int revision = Objects.hash(all.stream().map(l -> l.name() + l.player()).toList()) & 0x7FFFFFFF;
        var providers = engine.locked(() -> engine.registry().providers().providers().stream()
                .limit(MAX_ROWS).map(p -> new ServiceView.Provider(p.asn(), p.name(), blocks(p.prefixes()),
                        p.player().equals(me), p.retired())).toList());
        int credits = engine.locked(() -> engine.registry().providers().credits(me));
        return new ServiceView.Registry(session.pos, manage, operator, revision, health, session.query,
                find(session.query, all, endings, me), mine, others, endings.stream().limit(16).toList(),
                manage && engine.hasDevicePassword(node), id == null ? "" : id.toString(), session.deleted,
                providers, credits);
    }

    static ServiceScreens.Result search(ServiceScreens.Session session, String name) {
        var query = name.strip().toLowerCase(Locale.ROOT);
        if (query.length() > MAX_QUERY) return refused("invalid");
        session.query = query;
        return done("");
    }

    static ServiceScreens.Result act(NetworkService service, ServerPlayer player, ServiceScreens.Session session,
            NodePos node, ServiceAction action) {
        var engine = service.engine();
        if (action instanceof ServiceAction.SetPassword set) {
            if (set.password().length() > 64) return refused("invalid");
            engine.setDevicePassword(node, set.password().isEmpty() ? null
                    : set.password().getBytes(StandardCharsets.UTF_8));
            return done(set.password().isEmpty() ? "password_removed" : "password_set");
        }
        if (!(action instanceof ServiceAction.DeleteDomain || action instanceof ServiceAction.RestoreDomain)) {
            return refused("invalid");
        }
        if (!player.hasPermissions(2)) return refused("operator");
        if (action instanceof ServiceAction.DeleteDomain delete) {
            var restore = engine.locked(() -> engine.registry().take(delete.name()));
            if (restore == null) return refused("gone");
            session.restore = restore;
            session.deleted = delete.name();
            return done("deleted");
        }
        var restore = session.restore;
        if (restore == null) return refused("gone");
        session.restore = null;
        session.deleted = "";
        return engine.locked(restore::getAsBoolean) ? done("restored") : refused("taken");
    }
}
