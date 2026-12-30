package dev.trunkline.mod.diag;

import java.util.stream.Stream;
import dev.trunkline.core.router.RouterRole;
import dev.trunkline.core.engine.NetEngine;
import dev.trunkline.core.engine.Check;
import dev.trunkline.core.graph.NodeKind;
import dev.trunkline.core.graph.NodePos;
import dev.trunkline.core.graph.NodeSpec;
import dev.trunkline.mod.block.DeviceSettings;
import dev.trunkline.mod.net.NetworkService;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;

/** What works, what fails and why, and what to do next, for one block of the network. */
public final class Diagnosis {
    /** {@code step} names the advice given when the check fails. */
    public record Finding(String name, boolean ok, Component detail, String step) {
        public List<Component> lines() {
            var line = Component.translatable(ok ? "diag.trunkline.ok" : "diag.trunkline.fail", name, detail)
                    .withStyle(ok ? ChatFormatting.GREEN : ChatFormatting.RED);
            if (ok || step == null) return List.of(line);
            return List.of(line, Component.translatable("diag.trunkline.next",
                    Component.translatable("diag.trunkline.next." + step)).withStyle(ChatFormatting.YELLOW));
        }
    }

    private Diagnosis() {
    }

    private static Component detail(String key, Object... args) {
        return Component.translatable("diag.trunkline.detail." + key, args);
    }

    /** The core describes its checks in English for programs; players get the translation. */
    private static Component translated(String detail) {
        String key = switch (detail) {
            case "not part of the network" -> "not_in_network";
            case "no port is connected" -> "no_port";
            case "connected" -> "connected";
            case "nothing connected" -> "nothing_connected";
            case "no computer attached" -> "no_computer";
            case "disabled" -> "disabled";
            case "no address" -> "no_address";
            case "no_link", "no_dhcp_server", "acquiring", "address_conflict", "not_approved" -> detail;
            default -> null;
        };
        if (key != null) return detail(key);
        if (detail.startsWith("computer ")) return detail("computer", detail.substring(9));
        if (detail.startsWith("duplicate address ")) return detail("duplicate", detail.substring(18));
        if (detail.endsWith(", DHCP on")) return detail("dhcp_on", detail.substring(0, detail.length() - 9));
        if (detail.endsWith(", DHCP off")) return detail("dhcp_off", detail.substring(0, detail.length() - 10));
        return Component.literal(detail); // an address or a kind of device
    }

    private static Finding finding(Check check) {
        var detail = String.valueOf(check.detail());
        String step = switch (check.name()) {
            case "device", "link", "computer", "address" -> check.name();
            case "rack" -> "rack";
            default -> !check.name().startsWith("port ") ? null
                    : detail.equals("disabled") ? "port_disabled"
                    : detail.startsWith("duplicate") ? "port_duplicate" : "port_address";
        };
        return new Finding(check.name(), check.ok(), translated(detail), step);
    }

    public static List<Finding> device(NetworkService service, NodePos pos) {
        var out = new ArrayList<Finding>();
        var rack = service.racks().get(pos);
        if (rack != null) {
            out.add(new Finding("rack", rack.active(), rack.statusText(), "rack"));
            return out;
        }
        var engine = service.engine();
        var node = engine.node(pos);
        if (node == null) {
            out.add(new Finding("device", false, detail("not_in_network"), "device"));
            return out;
        }
        if (node.kind() == NodeKind.TOWER_MAST) {
            var below = new NodePos(pos.dim(), pos.x(), pos.y() - 1, pos.z());
            var base = engine.node(below);
            while (base != null && base.kind() == NodeKind.TOWER_MAST) {
                base = engine.node(new NodePos(pos.dim(), pos.x(), base.pos().y() - 1, pos.z()));
            }
            boolean ok = base != null && base.kind() == NodeKind.TOWER;
            out.add(new Finding("mast", ok, detail(ok ? "mast_extends" : "mast_no_tower"), "mast"));
            return out;
        }
        if (node.kind() == NodeKind.CABLE) {
            var medium = detail("medium." + node.medium().name().toLowerCase(java.util.Locale.ROOT));
            var colour = node.attribute(NodeSpec.COLOUR);
            out.add(new Finding("cable", true, colour.isEmpty() ? medium
                    : detail("coloured", medium, Component.translatable("color.minecraft." + colour)), null));
            return out;
        }
        for (var check : engine.diagnoseDevice(pos)) out.add(finding(check));
        busy(engine, pos, out);
        switch (node.kind()) {
            case ROUTER -> {
                internet(engine, pos, out);
                warnings(engine, pos, out);
            }
            case NIC -> {
                if (!service.nics().rackHasRoom(pos)) {
                    out.add(new Finding("rack", false, detail("rack_full"), "rack"));
                }
            }
            case ACCESS_POINT, TOWER -> {
                var tower = node.kind() == NodeKind.TOWER;
                var name = node.attribute(tower ? DeviceSettings.CHANNEL : DeviceSettings.SSID);
                out.add(new Finding(tower ? "channel" : "ssid", true,
                        detail(node.attribute(DeviceSettings.KEY).isEmpty() ? "network_open" : "network_key", name), null));
                out.add(new Finding("range", true, tower
                        ? detail("tower_range", Radio.range(engine, node), Radio.masts(engine, pos))
                        : detail("range", Radio.range(engine, node)), null));
                out.add(new Finding("clients", true, Component.literal(String.valueOf(engine.clients(pos).size())), null));
            }
            case BACKBONE -> backbone(service, pos, out);
            case PHONE -> phone(service, pos, out);
            default -> {
            }
        }
        return out;
    }

    /** Another provider on a cable, and a second router giving out addresses. */
    private static void warnings(NetEngine engine, NodePos pos, List<Finding> out) {
        if (engine.providerTaken(pos) != null) {
            out.add(new Finding("provider", false, detail("provider_taken"), "provider_taken"));
        }
        var second = engine.secondAddressGiver(pos);
        if (second == null) return;
        var other = second.other();
        Component name = second.name().isEmpty() ? Component.translatable("block.trunkline.router")
                : Component.literal(second.name());
        out.add(new Finding("addresses", false, second.sameOwner()
                ? detail("two_dhcp_own", name, other.x(), other.y(), other.z()) : detail("two_dhcp"), "two_dhcp"));
    }

    /** A link which makes packets wait or loses them is said to be busy. */
    private static void busy(NetEngine engine, NodePos pos, List<Finding> out) {
        boolean full = engine.locked(() -> {
            var id = engine.deviceId(pos);
            return id != null && engine.links(id).stream().anyMatch(link -> Stream.of(link.out(), link.in())
                    .anyMatch(s -> s != null && (s.drops() > 0 || s.queueUs() > 100_000)));
        });
        if (full) out.add(new Finding("busy", false, detail("busy"), "busy"));
    }

    /** Whether a home router has an outside connection, and whether it is paid for. */
    private static void internet(NetEngine engine, NodePos pos, List<Finding> out) {
        var state = engine.locked(() -> {
            var router = engine.router(pos);
            return router.role() == RouterRole.HOME ? router.wan().state() : null;
        });
        if (state != null) {
            out.add(new Finding("internet", state.equals("active"), detail("internet." + state), "internet"));
        }
    }

    private static void backbone(NetworkService service, NodePos pos, List<Finding> out) {
        var engine = service.engine();
        boolean enabled = engine.limits().backboneEnabled;
        out.add(new Finding("backbone", enabled, detail(enabled ? "backbone_on" : "backbone_off"),
                "backbone_disabled"));
        var pair = engine.node(pos).attribute(DeviceSettings.PAIR);
        if (pair.isEmpty()) {
            out.add(new Finding("pair", false, detail("not_paired"), "pair"));
            return;
        }
        var partner = engine.node(NodePos.parse(pair));
        boolean mutual = partner != null && partner.kind() == NodeKind.BACKBONE
                && partner.attribute(DeviceSettings.PAIR).equals(pos.toString());
        out.add(new Finding("pair", mutual, mutual ? Component.literal(pair) : detail("partner_gone"), "pair"));
    }

    private static void phone(NetworkService service, NodePos pos, List<Finding> out) {
        var phones = service.engine().phones();
        int host = phones.hostId(pos);
        var config = phones.config(host);
        out.add(new Finding("number", config != null,
                config != null ? Component.literal(config.identity()) : detail("no_number"), "number"));
        var status = phones.status(host);
        if (config != null && config.hasExchange()) {
            out.add(new Finding("exchange", status.registered(), status.registered() ? detail("registered")
                    : status.reason() == null ? detail("not_registered")
                    : detail("not_registered_because", status.reason()), "exchange"));
        }
        out.add(new Finding("call", true,
                Component.translatable("phone.trunkline.state." + status.state().code()), null));
    }
}
