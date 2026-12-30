package dev.trunkline.core.service;

import dev.trunkline.core.addr.Cidr;
import dev.trunkline.core.engine.NetException;
import java.util.List;

/**
 * What applies to devices without service. An open router (the usual) lets everything through. A closed one only lets
 * them reach the {@code free} addresses, the DHCP server and the registry, and may offer a {@code portal} page.
 */
public record AccessRules(boolean open, String portal, List<Cidr> free) {
    public static final int MAX_FREE = 16;
    public static final int MAX_PORTAL = 200;
    public static final AccessRules OPEN = new AccessRules(true, null, List.of());

    public AccessRules {
        if (open) {
            portal = null;
            free = List.of();
        }
        if (portal != null && portal.isEmpty()) portal = null;
        if (portal != null && (portal.length() > MAX_PORTAL || !portal.startsWith("https://") || portal.length() == 8
                || portal.chars().anyMatch(c -> c <= 32 || c > 126))) {
            throw new NetException("invalid", "the portal is an https:// address of up to " + MAX_PORTAL + " characters");
        }
        if (free.size() > MAX_FREE) throw new NetException("limit", "at most " + MAX_FREE + " free addresses");
        free = free.stream().map(Cidr::canonical).distinct().toList();
    }
}
