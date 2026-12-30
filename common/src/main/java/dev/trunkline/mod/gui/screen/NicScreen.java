package dev.trunkline.mod.gui.screen;

import static dev.trunkline.mod.gui.screen.Screens.Result.done;
import static dev.trunkline.mod.gui.screen.Screens.Result.refused;

import dev.trunkline.core.addr.Cidr;
import dev.trunkline.core.addr.Ip4;
import dev.trunkline.core.graph.NodePos;
import dev.trunkline.core.host.InterfaceInfo;
import dev.trunkline.mod.net.NetworkService;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import net.minecraft.core.BlockPos;

/** The state and the actions of the network interface screen. */
final class NicScreen {
    private NicScreen() {
    }

    private static InterfaceInfo info(NetworkService service, NodePos pos) {
        var bound = service.nics().bound(pos);
        if (bound == null) return null;
        return service.engine().host(bound.computerId()).interfaces().stream()
                .filter(i -> i.name().equals(bound.interfaceName())).findFirst().orElse(null);
    }

    /** Whether something of the network is beside the block. */
    private static boolean cabled(NetworkService service, NodePos pos) {
        var engine = service.engine();
        var node = engine.node(pos);
        if (node == null) return false;
        for (var face : dev.trunkline.core.graph.Face.values()) {
            var next = engine.node(pos.offset(face));
            if (next != null && node.open(face) && next.open(face.opposite())) return true;
        }
        return false;
    }

    static NicView view(NetworkService service, BlockPos block, NodePos pos, boolean manage) {
        var engine = service.engine();
        var bound = service.nics().bound(pos);
        var info = info(service, pos);
        var computer = bound == null ? null : service.computers().get(bound.computerId());
        var label = computer == null || computer.getLabel() == null ? "" : computer.getLabel();
        label = label.replaceAll("[\\p{Cntrl}\u00A7]", "");
        if (label.length() > 32) label = label.substring(0, 32);
        boolean cable = cabled(service, pos);
        boolean rackFull = !service.nics().rackHasRoom(pos);
        boolean manual = info != null && info.staticMode();
        var address = info == null || info.address() == null ? "" : info.address().toString();
        var router = info == null || info.gateway() == null ? "" : info.gateway().toString();
        List<String> dns = info == null ? List.of() : info.dns().stream().map(Ip4::toString).toList();

        Health health;
        if (bound == null) {
            health = problem(rackFull ? "problem.nic_rack" : "problem.nic_computer", Health.Fix.SHOW_HELP);
        } else if (!cable) {
            health = problem("problem.nic_cable", Health.Fix.SHOW_HELP);
        } else if (address.isEmpty() && info != null && "not_approved".equals(info.reason())) {
            health = problem("problem.nic_not_approved", Health.Fix.SHOW_HELP);
        } else if (address.isEmpty()) {
            health = problem("problem.nic_address", manual ? Health.Fix.AUTO_ADDRESS : Health.Fix.SHOW_HELP);
        } else {
            health = new Health(Health.Level.ONLINE, Health.Msg.of("health.nic_online",
                    bound.computerId(), info.address().address()), List.of());
        }
        boolean password = manage && engine.hasDevicePassword(pos);
        int computerId = bound == null ? -1 : bound.computerId();
        var configured = manual ? address + router + dns : "";
        int revision = Objects.hash(computerId, manual, configured, password) & 0x7FFFFFFF;
        if (!manage) {
            return new NicView(block, false, revision, health.problems().isEmpty()
                    ? new Health(health.level(), Health.Msg.of("health.nic_private"), List.of()) : health, "", -1, "",
                    false, "", false, "", "", List.of(), cable, rackFull, false, "");
        }
        return new NicView(block, true, revision, health, "", computerId, label, computer != null,
                bound == null ? "" : bound.interfaceName(), manual, address, router, new ArrayList<>(dns), cable,
                rackFull, password, engine.deviceId(pos) == null ? "" : engine.deviceId(pos).toString());
    }

    private static Health problem(String key, Health.Fix fix) {
        var text = Health.Msg.of(key);
        return new Health(Health.Level.ATTENTION, text, List.of(new Health.Problem(text, fix, -1)));
    }

    static Screens.Result act(NetworkService service, NodePos pos, ScreenAction action) {
        var engine = service.engine();
        if (action instanceof ScreenAction.SetPassword set) {
            engine.setDevicePassword(pos, set.password().isEmpty() ? null
                    : set.password().getBytes(StandardCharsets.UTF_8));
            return done(set.password().isEmpty() ? "password_removed" : "password_set");
        }
        if (!(action instanceof ScreenAction.Wireless wireless
                && wireless.action() instanceof WirelessAction.SetAddress set)) {
            return refused("invalid");
        }
        var bound = service.nics().bound(pos);
        if (bound == null) return refused("no_computer");
        var host = engine.host(bound.computerId());
        if (!set.manual()) {
            host.configureDhcp(bound.interfaceName());
            return done("saved");
        }
        var dns = new ArrayList<Ip4>();
        for (var text : set.dns().split("[, ]+")) if (!text.isEmpty()) dns.add(Ip4.parse(text));
        host.configureStatic(bound.interfaceName(), Cidr.parse(set.address().strip()),
                set.router().isBlank() ? null : Ip4.parse(set.router().strip()), dns);
        return done("saved");
    }
}
