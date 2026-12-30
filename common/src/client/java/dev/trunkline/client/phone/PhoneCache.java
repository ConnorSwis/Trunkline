package dev.trunkline.client.phone;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * What the screens keep about one phone, by phone id: at most {@link #MOST} phones, the one used longest ago going
 * first. Nothing here is written anywhere; it is emptied when the player leaves a world.
 */
final class PhoneCache<V> extends LinkedHashMap<String, V> {
    static final int MOST = 8;

    PhoneCache() {
        super(16, 0.75f, true);
    }

    @Override
    protected boolean removeEldestEntry(Map.Entry<String, V> eldest) {
        return size() > MOST;
    }
}
