package dev.trunkline.mod.block;

import dev.trunkline.core.graph.NodePos;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/** The node attributes a device block can carry, with their limits and defaults. */
public final class DeviceSettings {
    public static final String SSID = "ssid";
    public static final String CHANNEL = "channel";
    public static final String KEY = "key";
    /** The exchange domain an access point or tower announces to phones. */
    public static final String CARRIER = "carrier";
    public static final String PAIR = "pair";
    public static final String OWNER = "owner";
    /** The device's own name ({@code DeviceNames}). A router keeps its name with its other settings. */
    public static final String NAME = "name";
    /** The names a switch, access point or tower keeps for devices, one {@code id name} a line. */
    public static final String LABELS = "labels";
    /** A router's role: home, routed, access or border. Absent on routers of old worlds, which count as routed. */
    public static final String ROLE = "role";
    /** A router's or switch's hardware tier (a backbone terminal: enterprise once upgraded). Absent on old ones. */
    public static final String TIER = "tier";
    /** The number (decimal) of the provider an access or border router works for. */
    public static final String ASN = "asn";
    /** A home router's outside port: {@code auto} or a face ordinal. */
    public static final String WAN = "wan";
    /** A home router its owner manages for a customer: a home password gives the home side only. */
    public static final String MANAGED = "managed";
    /** Only the owner, operators and creative mode may remove the block. */
    public static final String KEEP = "keep";
    /** The device's own accent colour ({@link Accent}); every device may have one. */
    public static final String ACCENT = "accent";
    public static final int MAX_NAME = 32;
    public static final int MAX_KEY = 64;

    private DeviceSettings() {
    }

    /**
     * What a freshly placed device uses: an open access point named after its position, and a tower channel
     * named after its owner, so that only towers of the same owner link without being configured. A router
     * starts as a basic home router and a switch as a basic switch.
     */
    public static Map<String, String> defaults(DeviceType type, NodePos pos, UUID owner) {
        var out = new HashMap<String, String>();
        var place = String.format(Locale.ROOT, "%04x", pos.toString().hashCode() & 0xFFFF);
        if (type == DeviceType.ACCESS_POINT) out.put(SSID, "net-" + place);
        if (type == DeviceType.TOWER) {
            out.put(CHANNEL, "tower-" + (owner == null ? place : owner.toString().substring(0, 8)));
        }
        if (type == DeviceType.ROUTER) {
            out.put(ROLE, "home");
            out.put(WAN, "auto");
        }
        if (type == DeviceType.ROUTER || type == DeviceType.SWITCH) out.put(TIER, "basic");
        return out;
    }

    /** A carrier is a domain name, or an exchange's address[:port]. */
    public static boolean validCarrier(String text) {
        return text != null && text.length() <= 253 && (dev.trunkline.core.registry.DnsNames.isHostName(text)
                && !text.matches("[0-9.]+")
                || dev.trunkline.core.phone.PhoneNames.parse("ip:" + text) != null);
    }

    /** The settings a type of device may store. */
    public static boolean applies(DeviceType type, String key) {
        return switch (key) {
            case ACCENT -> true;
            case SSID -> type == DeviceType.ACCESS_POINT;
            case CHANNEL -> type == DeviceType.TOWER;
            case KEY, CARRIER -> type == DeviceType.ACCESS_POINT || type == DeviceType.TOWER;
            case PAIR -> type == DeviceType.BACKBONE;
            case NAME -> type != DeviceType.ROUTER;
            case ROLE, WAN, ASN -> type == DeviceType.ROUTER;
            case TIER -> type == DeviceType.ROUTER || type == DeviceType.SWITCH || type == DeviceType.BACKBONE;
            case LABELS -> type == DeviceType.SWITCH || type == DeviceType.ACCESS_POINT || type == DeviceType.TOWER;
            case KEEP -> true;
            case MANAGED -> type == DeviceType.ROUTER;
            default -> false;
        };
    }
}
