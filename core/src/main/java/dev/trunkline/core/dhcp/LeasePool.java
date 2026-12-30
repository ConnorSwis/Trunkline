package dev.trunkline.core.dhcp;

import dev.trunkline.core.addr.DeviceId;
import dev.trunkline.core.addr.Ip4;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.TreeMap;
import java.util.function.Predicate;

/** Leases of one DHCP range. Offers are short reservations; acknowledged leases last the lease time. */
public final class LeasePool {
    public record Lease(DeviceId client, Ip4 address, long expiresTick, boolean bound) {
    }

    private final TreeMap<DeviceId, Lease> leases = new TreeMap<>();

    public void expire(long now) {
        leases.values().removeIf(lease -> lease.expiresTick() <= now);
    }

    public Lease get(DeviceId client) {
        return leases.get(client);
    }

    public List<Lease> leases() {
        return new ArrayList<>(leases.values());
    }

    public void remove(DeviceId client) {
        leases.remove(client);
    }

    public void clear() {
        leases.clear();
    }

    public void restore(Lease lease) {
        leases.put(lease.client(), lease);
    }

    private boolean takenByAnother(DeviceId client, Ip4 address) {
        for (var lease : leases.values()) {
            if (lease.address().equals(address) && !lease.client().equals(client)) return true;
        }
        return false;
    }

    /**
     * Picks an address in {@code first..last} for the client, keeping its previous one if possible. Addresses
     * that {@code inUse} reports (seen on the segment) are never offered. Null when the pool is exhausted.
     */
    public Ip4 offer(DeviceId client, Ip4 first, Ip4 last, long now, long offerTicks, int maxLeases, Predicate<Ip4> inUse) {
        expire(now);
        var existing = leases.get(client);
        if (existing != null && existing.address().compareTo(first) >= 0 && existing.address().compareTo(last) <= 0
                && !inUse.test(existing.address())) {
            return existing.address();
        }
        leases.remove(client);
        if (leases.size() >= maxLeases) return null;
        // Looked up once: asking every lease about every candidate grows with the square of a full pool. The
        // client's own lease is gone by now.
        var taken = new HashSet<Ip4>();
        for (var lease : leases.values()) taken.add(lease.address());
        for (long v = Integer.toUnsignedLong(first.value()); v <= Integer.toUnsignedLong(last.value()); v++) {
            var candidate = new Ip4((int) v);
            if (!taken.contains(candidate) && !inUse.test(candidate)) {
                leases.put(client, new Lease(client, candidate, now + offerTicks, false));
                return candidate;
            }
        }
        return null;
    }

    /** Binds or renews. False (NAK) if the address is outside the range or belongs to someone else. */
    public boolean acknowledge(DeviceId client, Ip4 address, Ip4 first, Ip4 last, long now, long leaseTicks,
            int maxLeases, Predicate<Ip4> inUse) {
        expire(now);
        if (address.compareTo(first) < 0 || address.compareTo(last) > 0 || takenByAnother(client, address)
                || inUse.test(address) || (!leases.containsKey(client) && leases.size() >= maxLeases)) {
            return false;
        }
        leases.put(client, new Lease(client, address, now + leaseTicks, true));
        return true;
    }
}
