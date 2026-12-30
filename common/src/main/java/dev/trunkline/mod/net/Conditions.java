package dev.trunkline.mod.net;

import dev.trunkline.core.engine.Check;
import dev.trunkline.core.engine.NetEngine;
import dev.trunkline.core.graph.Face;
import dev.trunkline.core.graph.NodePos;
import dev.trunkline.core.graph.NodeSpec;
import dev.trunkline.core.phone.PhoneState;
import dev.trunkline.core.router.Router;
import dev.trunkline.mod.block.DeviceType;
import dev.trunkline.mod.block.Lights;
import dev.trunkline.mod.fax.FaxBlockEntity;
import dev.trunkline.mod.gui.screen.Health;
import dev.trunkline.mod.rack.RackManager;
import java.util.List;
import java.util.Locale;
import net.minecraft.network.chat.contents.TranslatableContents;

/**
 * What is wrong with a device, or still missing: only what is certainly true from state which exists. The light
 * and the sentence on the device's screen both come from here, so they cannot disagree.
 */
public final class Conditions {
    /** How long something may be missing before it is a fault: addresses and registrations take a moment. */
    public static final int GRACE_TICKS = 100;

    /** {@code level} is {@link Lights#SETUP} or {@link Lights#FAULT}. */
    public record Condition(Lights level, Health.Msg sentence) {
        static Condition setup(String key, Object... args) {
            return new Condition(Lights.SETUP, Health.Msg.of("light." + key, args));
        }

        static Condition fault(String key, Object... args) {
            return new Condition(Lights.FAULT, Health.Msg.of("light." + key, args));
        }
    }

    /** Since when something has been missing, kept between two looks; -1 while nothing is. */
    static final class Wait {
        long since = -1;

        boolean over(boolean missing, long tick) {
            if (!missing) {
                since = -1;
                return false;
            }
            if (since < 0) since = tick;
            return tick - since >= GRACE_TICKS;
        }
    }

    private Conditions() {
    }

    static Condition rack(RackManager.Rack rack) {
        if (rack == null || rack.active()) return null;
        var key = rack.statusText().getContents() instanceof TranslatableContents t ? t.getKey() : "";
        // Switched off on purpose, or by something which passes by itself, is dark and not a fault.
        return switch (key.substring(key.lastIndexOf('.') + 1)) {
            case "owner_limit" -> Condition.fault("rack_owner_limit");
            case "server_limit" -> Condition.fault("rack_server_limit");
            case "chunk" -> Condition.fault("rack_chunk");
            case "dimension" -> Condition.fault("rack_dimension");
            default -> null;
        };
    }

    static Condition router(NetworkService service, NodeSpec spec, java.util.function.IntPredicate cabled,
            Wait wait, long tick) {
        var router = service.engine().router(spec.pos());
        var ports = router.ports();
        boolean any = false, working = false, waiting = false, noAddress = false;
        String unaddressed = "";
        for (var port : ports) {
            int i = port.port();
            if (router.conflicted(i)) return Condition.fault("router_conflict", side(i));
            if (!cabled.test(i)) continue;
            any = true;
            var config = port.config();
            if (!config.enabled()) continue;
            // The provider side of a home router has no address until a provider serves it.
            if (config.address() == null && i == router.wan().port()) {
                waiting = true;
                continue;
            }
            if (config.address() == null) {
                if (!noAddress) unaddressed = side(i);
                noAddress = true;
            } else {
                working = true;
            }
        }
        var starved = starved(router, ports, cabled);
        if (wait.over(starved >= 0, tick)) return Condition.fault("router_no_dhcp", side(starved));
        if (noAddress) return Condition.setup("router_no_address", unaddressed);
        // "All connected ports are off" only when that is so: an enabled provider port waiting for its provider is not.
        return any && !working && !waiting ? Condition.setup("router_off") : null;
    }

    /** A cabled port which gives out no addresses while a device there waits for one, or -1. */
    private static int starved(Router router, List<Router.PortStatus> ports,
            java.util.function.IntPredicate cabled) {
        List<Router.Device> devices = null;
        for (var port : ports) {
            var config = port.config();
            if (!config.enabled() || config.dhcp() || config.address() == null || !cabled.test(port.port())) continue;
            if (devices == null) devices = router.devices();
            for (var device : devices) {
                if (device.attached() && device.port() == port.port() && device.address() == null) return port.port();
            }
        }
        return -1;
    }

    private static String side(int port) {
        return "@gui.trunkline.side." + Face.values()[port].name().toLowerCase(Locale.ROOT);
    }

    private static Check check(List<Check> checks, String name) {
        return checks.stream().filter(c -> c.name().equals(name)).findFirst().orElse(null);
    }

    /** A cabled network interface. Without a computer, or with one which is off, it is merely unused. */
    static Condition nic(NetworkService service, NodePos pos, Wait wait, long tick) {
        var checks = service.engine().diagnoseDevice(pos);
        var computer = check(checks, "computer");
        var address = check(checks, "address");
        boolean missing = computer != null && computer.ok() && address != null && !address.ok();
        boolean long_enough = wait.over(missing, tick);
        // A computer which wants this block and is refused by the rack in its chunk.
        if (service.nics().waiting(pos) && !service.nics().rackHasRoom(pos)) return Condition.fault("nic_rack");
        if (missing && "address_conflict".equals(address.detail())) return Condition.fault("address_conflict");
        return long_enough ? Condition.fault("nic_no_address") : null;
    }

    static Condition radio(NetEngine engine, NodePos pos) {
        return engine.reachesRouter(pos) ? null : Condition.setup("radio_no_router");
    }

    static Condition backbone(NetEngine engine, NodeSpec spec, boolean cabled) {
        if (!engine.limits().backboneEnabled) return null;
        var pair = spec.attribute(dev.trunkline.mod.block.DeviceSettings.PAIR);
        if (pair.isEmpty()) return cabled ? Condition.setup("backbone_unpaired") : null;
        var partner = engine.node(NodePos.parse(pair));
        boolean there = partner != null && partner.kind() == spec.kind()
                && partner.attribute(dev.trunkline.mod.block.DeviceSettings.PAIR).equals(spec.pos().toString());
        return there ? null : Condition.fault("backbone_lost");
    }

    static Condition registry(NetEngine engine, NodePos pos) {
        if (!engine.reachesRouter(pos)) return Condition.setup("registry_no_router");
        boolean none = engine.locked(() -> engine.registry().domains().isEmpty());
        return none ? Condition.setup("registry_empty") : null;
    }

    /** A desk phone or a fax machine ({@code fax} is its block entity, or null for a phone). */
    static Condition phone(NetworkService service, NodePos pos, DeviceType type, FaxBlockEntity fax, boolean cabled,
            Wait wait, long tick) {
        if (fax != null) {
            // Only set while a received fax is waiting to be printed.
            switch (fax.printer()) {
                case "no_paper" -> {
                    return Condition.fault("fax_paper");
                }
                case "no_ink" -> {
                    return Condition.fault("fax_ink");
                }
                case "output_full" -> {
                    return Condition.fault("fax_output");
                }
                default -> {
                }
            }
        }
        if (!cabled) return null;
        var engine = service.engine();
        var phones = engine.phones();
        int host = phones.hostId(pos);
        var config = phones.config(host);
        if (config == null) {
            wait.over(false, tick);
            return Condition.setup(type == DeviceType.FAX ? "fax_number" : "phone_number");
        }
        var address = check(engine.diagnoseDevice(pos), "address");
        boolean missing = address != null && !address.ok();
        boolean long_enough = wait.over(missing, tick);
        if (missing && "address_conflict".equals(address.detail())) return Condition.fault("address_conflict");
        if (missing) return long_enough ? Condition.fault("phone_no_address") : null;
        if (!config.hasExchange()) return null;
        var status = phones.status(host);
        // In any other state the reason belongs to a call, not to the registration.
        if (status.registered() || status.state() != PhoneState.IDLE || status.reason() == null) return null;
        return switch (status.reason()) {
            case "timeout", "no_route", "not_found", "nxdomain" -> Condition.fault("phone_unreachable");
            default -> Condition.fault("phone_refused");
        };
    }
}
