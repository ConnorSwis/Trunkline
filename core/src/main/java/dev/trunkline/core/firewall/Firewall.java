package dev.trunkline.core.firewall;

import dev.trunkline.core.addr.Ip4;
import java.util.List;

/** Ordered rules: the first match wins, default allow. */
public final class Firewall {
    public static final int MAX_RULES = 64;

    private Firewall() {
    }

    public static boolean allows(List<Rule> rules, String proto, Ip4 source, Ip4 destination, int destinationPort) {
        for (var rule : rules) {
            if (rule.matches(proto, source, destination, destinationPort)) return rule.allow();
        }
        return true;
    }
}
