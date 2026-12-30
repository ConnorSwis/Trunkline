package dev.trunkline.mod.gui.services;

import java.util.stream.Stream;
import java.util.Objects;
import java.util.Locale;
import dev.trunkline.core.graph.Face;
import dev.trunkline.core.engine.LinkView;
import dev.trunkline.core.addr.Ip4;
import dev.trunkline.core.engine.Check;
import dev.trunkline.core.graph.NodeKind;
import dev.trunkline.core.graph.NodePos;
import dev.trunkline.mod.block.DeviceBlock;
import dev.trunkline.mod.block.DeviceType;
import dev.trunkline.mod.block.NetworkBlock;
import dev.trunkline.mod.device.DeviceNames;
import dev.trunkline.mod.diag.Diagnosis;
import dev.trunkline.mod.diag.Radio;
import dev.trunkline.mod.gui.Permissions;
import dev.trunkline.mod.gui.screen.Health;
import dev.trunkline.mod.net.NetworkService;
import dev.trunkline.mod.net.Positions;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.server.level.ServerPlayer;

/**
 * The analyzer's report: what {@link Diagnosis} finds, as the links of a path. Somebody who may not manage the
 * device sees only that. Its owner also learns whether the way on to the name registry works, without any
 * address of a router on it.
 */
public final class PathReport {
    static final int MAX_NETWORKS = 32;
    private static final Set<String> FACTS = Set.of("channel", "ssid", "range", "clients", "call");

    private PathReport() {
    }

    private static final Health.Msg NONE = new Health.Msg("", List.of());

    /** A translatable or literal text as something a packet can carry. */
    static Health.Msg msg(Component text) {
        if (text.getContents() instanceof TranslatableContents t) {
            var args = new ArrayList<String>();
            for (var arg : t.getArgs()) {
                args.add(arg instanceof Component c && c.getContents() instanceof TranslatableContents inner
                        && inner.getArgs().length == 0 ? "@" + inner.getKey()
                        : arg instanceof Component c ? c.getString() : String.valueOf(arg));
            }
            return new Health.Msg(t.getKey(), List.copyOf(args));
        }
        return Health.Msg.of("literal", text.getString());
    }

    private static Health.Msg title(String name) {
        return name.startsWith("port ") ? Health.Msg.of("step.port", "@gui.trunkline.side." + name.substring(5))
                : Health.Msg.of("step." + name);
    }

    private static String icon(String name, NodeKind kind) {
        if (name.startsWith("port ")) return "CABLE";
        return switch (name) {
            case "link", "mast", "cable" -> "CABLE";
            case "computer", "address" -> "COMPUTER";
            case "rack" -> "RACK";
            case "backbone", "pair" -> "BACKBONE";
            case "number", "exchange" -> "PHONE";
            default -> kind == null ? "OFF" : kind == NodeKind.NIC ? "COMPUTER"
                    : kind == NodeKind.TOWER_MAST ? "TOWER" : kind.name();
        };
    }

    public static ServiceView.Report device(NetworkService service, ServerPlayer player, BlockPos block, NodePos pos) {
        var engine = service.engine();
        var node = engine.node(pos);
        var kind = node == null ? null : node.kind();
        boolean manage = Permissions.canManage(service, player, pos);
        var state = player.serverLevel().getBlockState(block).getBlock();
        boolean rack = state instanceof DeviceBlock device && device.type() == DeviceType.RACK;
        var blockName = state instanceof NetworkBlock || state instanceof DeviceBlock ? state.getDescriptionId() : "";

        var findings = Diagnosis.device(service, pos);
        var steps = new ArrayList<ServiceView.Step>();
        var facts = new ArrayList<ServiceView.Fact>();
        var own = DeviceNames.seen(service, player, pos);
        if (!own.isEmpty()) facts.add(new ServiceView.Fact(title("name"), Health.Msg.of("literal", own)));
        // The first link is the block the analyzer was used on.
        if (!rack && node != null) {
            steps.add(new ServiceView.Step(icon("device", kind), Health.Msg.of("step.here", "@" + blockName),
                    ServiceView.State.OK, Health.Msg.of("step.here.detail"), NONE));
        }
        boolean broken = false;
        for (var finding : findings) {
            var name = finding.name();
            if (name.equals("device") && finding.ok()) continue;
            if (FACTS.contains(name)) {
                facts.add(new ServiceView.Fact(title(name), msg(finding.detail())));
                continue;
            }
            // A port which is wrong does not hide what the other ports of a router do.
            boolean branch = name.startsWith("port ");
            var stateOf = broken && !branch ? ServiceView.State.UNCHECKED
                    : finding.ok() ? ServiceView.State.OK : ServiceView.State.BROKEN;
            var fix = stateOf == ServiceView.State.BROKEN && finding.step() != null
                    ? Health.Msg.of("fix." + finding.step()) : NONE;
            steps.add(new ServiceView.Step(icon(name, kind), title(name), stateOf,
                    stateOf == ServiceView.State.UNCHECKED ? Health.Msg.of("step.unchecked") : msg(finding.detail()),
                    fix));
            broken |= !finding.ok() && !branch;
        }
        if (manage && kind == NodeKind.NIC) beyond(service, pos, broken, steps);
        if (manage && !rack && node != null) links(service, pos, facts);

        var bad = steps.stream().filter(s -> s.state() == ServiceView.State.BROKEN).findFirst().orElse(null);
        var warn = steps.stream().anyMatch(s -> s.state() == ServiceView.State.WARN);
        // What the block's own light says, in the same words as on its screen.
        var light = service.lights().condition(pos);
        var health = light != null
                ? new Health(Health.Level.ATTENTION, light.sentence(), List.of())
                : bad != null
                ? new Health(Health.Level.ATTENTION, Health.Msg.of("report.health.broken"), List.of())
                : warn ? new Health(Health.Level.ATTENTION, Health.Msg.of("report.health.warn"), List.of())
                : new Health(Health.Level.ONLINE, Health.Msg.of("report.health.ok"), List.of());
        return new ServiceView.Report(block, manage, 0, health, false, blockName,
                List.copyOf(steps.subList(0, Math.min(steps.size(), 64))), List.copyOf(facts),
                networks(service, player));
    }

    /** Speed, use, waiting and losses of each connection of the device. */
    private static void links(NetworkService service, NodePos pos, List<ServiceView.Fact> facts) {
        var engine = service.engine();
        var links = engine.locked(() -> {
            var id = engine.deviceId(pos);
            return id == null ? List.<LinkView>of() : engine.links(id);
        });
        for (var link : links.stream().limit(8).toList()) {
            if (!link.up() || link.limit() == 0) continue;
            long use = 0, queue = 0, drops = 0;
            for (var sample : Stream.of(link.out(), link.in()).filter(Objects::nonNull).toList()) {
                use += sample.bytesPerSecond();
                queue = Math.max(queue, sample.queueUs());
                drops += sample.drops();
            }
            var label = link.port() < 0 ? Health.Msg.of("step.link_fact")
                    : Health.Msg.of("step.port", "@gui.trunkline.side."
                            + Face.values()[link.port()].name().toLowerCase(Locale.ROOT));
            facts.add(new ServiceView.Fact(label, Health.Msg.of("link_figures", link.limit() / 1000, use / 1000,
                    queue / 1000, drops)));
        }
    }

    /** From the computer's interface to the name registry: through which routers, or what stops it. */
    private static void beyond(NetworkService service, NodePos pos, boolean broken, List<ServiceView.Step> steps) {
        var engine = service.engine();
        var computer = engine.diagnoseDevice(pos).stream().filter(c -> c.name().equals("computer")).findFirst()
                .map(c -> String.valueOf(c.detail())).orElse("");
        List<Check> checks = null;
        if (!broken && computer.startsWith("computer ")) {
            checks = engine.diagnose(Integer.parseInt(computer.substring(9)), Ip4.REGISTRY, 0);
        }
        var path = checks == null ? null
                : checks.stream().filter(c -> c.name().equals("path")).findFirst().orElse(null);
        if (path == null) {
            steps.add(new ServiceView.Step("REGISTRY", Health.Msg.of("step.registry"), ServiceView.State.UNCHECKED,
                    Health.Msg.of("step.unchecked"), NONE));
            return;
        }
        var parts = String.valueOf(path.detail()).split(" -> ");
        int routers = parts.length - 1;
        if (routers > 0) {
            steps.add(new ServiceView.Step("ROUTER", Health.Msg.of(routers == 1 ? "step.router" : "step.routers",
                    routers), ServiceView.State.OK, Health.Msg.of("step.router.detail"), NONE));
        }
        if (path.ok()) {
            steps.add(new ServiceView.Step("REGISTRY", Health.Msg.of("step.registry"), ServiceView.State.OK,
                    Health.Msg.of("step.registry.ok"), NONE));
            return;
        }
        // Only the reason: the rest of the text names routers.
        var last = parts[parts.length - 1];
        var code = last.substring(0, Math.max(0, last.indexOf(':')));
        var known = Set.of("no_route", "unreachable", "firewall", "ttl_expired", "restricted", "queue_full",
                "no_coverage", "nat_refused", "nat_full", "no_transit", "not_approved").contains(code) ? code : "other";
        // Names are optional: a network without a registry still works.
        steps.add(new ServiceView.Step("REGISTRY", Health.Msg.of("step.registry"), ServiceView.State.WARN,
                Health.Msg.of("path." + known), Health.Msg.of("path." + known + ".fix")));
    }

    public static ServiceView.Report survey(NetworkService service, ServerPlayer player, BlockPos at) {
        var networks = networks(service, player);
        var health = new Health(Health.Level.ONLINE, networks.isEmpty() ? Health.Msg.of("survey.none")
                : Health.Msg.of(networks.size() == 1 ? "survey.one" : "survey.many", networks.size()), List.of());
        return new ServiceView.Report(at, false, 0, health, true, "", List.of(), List.of(), networks);
    }

    /** The access points and towers whose radio reaches the player, nearest first. */
    static List<ServiceView.Network> networks(NetworkService service, ServerPlayer player) {
        var engine = service.engine();
        var here = Positions.node(player.level(), player.blockPosition());
        var out = new ArrayList<ServiceView.Network>();
        for (var kind : List.of(NodeKind.ACCESS_POINT, NodeKind.TOWER)) {
            for (var node : engine.nodesOfKind(kind)) {
                if (!node.pos().dim().equals(here.dim())) continue;
                double distance = node.pos().distance(here);
                int range = Radio.range(engine, node);
                if (distance > range) continue;
                boolean tower = kind == NodeKind.TOWER;
                // Drawn literally: a name saved with formatting codes cannot colour or hide.
                var name = node.attribute(tower ? "channel" : "ssid").replaceAll("[\\p{Cntrl}\u00A7]", "");
                out.add(new ServiceView.Network(name, (int) Math.round(distance), range,
                        !node.attribute("key").isEmpty(), tower));
            }
        }
        out.sort(Comparator.comparingInt(ServiceView.Network::distance).thenComparing(ServiceView.Network::name));
        return List.copyOf(out.subList(0, Math.min(out.size(), MAX_NETWORKS)));
    }
}
