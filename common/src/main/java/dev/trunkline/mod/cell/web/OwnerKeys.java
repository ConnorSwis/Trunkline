package dev.trunkline.mod.cell.web;

import dev.trunkline.core.secure.SiteCert;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The owner keys of domains as the registry gave them, kept for five minutes (docs/protocols/secure.md).
 * Shared by the phones of a world; the registry's anycast address cannot be forged.
 */
public final class OwnerKeys {
    static final long LIFE_MILLIS = 300_000;
    private static final int MAX = 256;

    private record Entry(byte[] key, long expires) {
    }

    private final Map<String, Entry> keys = new LinkedHashMap<>();

    /** The domain whose key speaks for a host, or null if it is no domain name. */
    static String domain(String host) {
        return SiteCert.isSiteName(host) ? SiteCert.registeredDomain(host) : null;
    }

    synchronized byte[] get(String domain, long now) {
        var entry = keys.get(domain);
        return entry == null || now >= entry.expires || now < entry.expires - LIFE_MILLIS ? null : entry.key;
    }

    synchronized void put(String domain, byte[] key, long now) {
        keys.remove(domain);
        keys.put(domain, new Entry(key.clone(), now + LIFE_MILLIS));
        while (keys.size() > MAX) keys.remove(keys.keySet().iterator().next());
    }

    synchronized void forget(String domain) {
        keys.remove(domain);
    }
}
