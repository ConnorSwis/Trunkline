package dev.trunkline.core.registry;

import dev.trunkline.core.addr.Ip4;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

/** Name syntax of docs/protocols/basics.md. */
public final class DnsNames {
    private DnsNames() {
    }

    /** Lower-case letters, digits and hyphens, labels of 1..63, at most 253 in total. */
    public static boolean isHostName(String name) {
        return valid(name, false);
    }

    /** As {@link #isHostName}, also allowing {@code _service} labels and a leftmost {@code *} (record owners). */
    /** A delegation in a DNS reply: the zone handed down and the addresses of its name servers. */
    public record Referral(String zone, List<Ip4> servers) {
    }

    /**
     * The referral in {@code reply} to a question about {@code name}: NS records with glue for the name or a suffix
     * of it which is longer than {@code below}, the zone referred to so far. Null if there is none.
     */
    public static Referral referral(Map<?, ?> reply, String name, String below) {
        if (!(reply.get("ns") instanceof List<?> authority) || !(reply.get("ar") instanceof List<?> additional)) {
            return null;
        }
        String zone = null;
        var hosts = new HashSet<Object>();
        for (var entry : authority) {
            if (entry instanceof Map<?, ?> ns && "NS".equals(ns.get("t")) && ns.get("n") instanceof String n
                    && (name.equals(n) || name.endsWith("." + n))) {
                if (zone == null) zone = n;
                if (n.equals(zone)) hosts.add(ns.get("d"));
            }
        }
        if (zone == null || zone.length() <= below.length()) return null;
        var servers = new ArrayList<Ip4>();
        for (var entry : additional) {
            if (entry instanceof Map<?, ?> glue && "A".equals(glue.get("t")) && hosts.contains(glue.get("n"))
                    && glue.get("a") instanceof String a && servers.size() < 8) {
                try {
                    servers.add(Ip4.parse(a));
                } catch (IllegalArgumentException e) {
                    // Not an address: that server cannot be asked.
                }
            }
        }
        return servers.isEmpty() ? null : new Referral(zone, List.copyOf(servers));
    }

    public static boolean isRecordName(String name) {
        return valid(name, true);
    }

    private static boolean valid(String name, boolean records) {
        if (name == null || name.isEmpty() || name.length() > 253) return false;
        var labels = name.split("\\.", -1);
        for (int i = 0; i < labels.length; i++) {
            var label = labels[i];
            if (records && i == 0 && label.equals("*")) continue;
            if (records && label.startsWith("_")) label = label.substring(1);
            if (label.isEmpty() || labels[i].length() > 63) return false;
            for (int j = 0; j < label.length(); j++) {
                char c = label.charAt(j);
                if (!(c >= 'a' && c <= 'z' || c >= '0' && c <= '9' || c == '-')) return false;
            }
        }
        return true;
    }
}
