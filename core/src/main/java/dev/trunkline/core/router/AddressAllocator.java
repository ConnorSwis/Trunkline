package dev.trunkline.core.router;

import dev.trunkline.core.addr.Cidr;
import dev.trunkline.core.addr.Ip4;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Records which owner holds which prefix, and hands out free /24s of 10.0.0.0/8. A prefix is only announced
 * to other routers if its router's owner holds it and nobody else holds anything overlapping.
 */
public final class AddressAllocator {
    public static final Cidr RESERVED = Cidr.parse("10.255.0.0/16");
    /** Shortest prefix that can be claimed by hand, so that nobody can reserve large parts of the pool. */
    public static final int MIN_CLAIM_PREFIX = 22;
    public static final int MAX_CLAIMS_PER_OWNER = 64;

    public record Claim(Cidr prefix, String owner, String holder) {
    }

    /** Keyed by the holding port, so that reconfiguring or removing the port releases it. */
    private final Map<String, Claim> claims = new LinkedHashMap<>();

    public List<Claim> claims() {
        return new ArrayList<>(claims.values());
    }

    public void restore(Claim claim) {
        claims.put(claim.holder(), claim);
    }

    public void release(String holder) {
        claims.remove(holder);
    }

    private boolean heldByOther(Cidr prefix, String owner) {
        return claims.values().stream().anyMatch(c -> !c.owner().equals(owner) && c.prefix().overlaps(prefix));
    }

    /** Claims a hand-configured prefix. Returns false (no claim) if it is not available to this owner. */
    public boolean claim(Cidr prefix, String owner, String holder) {
        claims.remove(holder);
        var canonical = prefix.canonical();
        if (canonical.prefix() < MIN_CLAIM_PREFIX || RESERVED.overlaps(canonical)
                || heldByOther(canonical, owner)
                || claims.values().stream().filter(c -> c.owner().equals(owner)).count() >= MAX_CLAIMS_PER_OWNER) {
            return false;
        }
        claims.put(holder, new Claim(canonical, owner, holder));
        return true;
    }

    /** The next /24 that overlaps no claim at all, claimed for this port; null if the pool is exhausted. */
    public Cidr allocate(String owner, String holder) {
        claims.remove(holder);
        for (int block = 0x0A0001; block < 0x0AFF00; block++) {
            var candidate = new Cidr(new Ip4(block << 8), 24);
            if (claims.values().stream().noneMatch(c -> c.prefix().overlaps(candidate))) {
                claims.put(holder, new Claim(candidate, owner, holder));
                return candidate;
            }
        }
        return null;
    }

    public boolean holds(String owner, Cidr prefix) {
        return !heldByOther(prefix.canonical(), owner)
                && claims.values().stream().anyMatch(c -> c.owner().equals(owner) && c.prefix().contains(prefix.canonical()));
    }
}
