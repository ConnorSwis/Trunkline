package dev.trunkline.client.phone;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** What is kept by phone id stays at most eight phones. */
class PhoneCacheTest {
    @Test
    void theNinthPhonePushesOutTheOneUsedLongestAgo() {
        var cache = new PhoneCache<Integer>();
        for (int i = 0; i < PhoneCache.MOST; i++) cache.put("phone" + i, i);
        // Looking at the first one makes the second the oldest.
        assertEquals(0, cache.get("phone0"));
        cache.put("ninth", 9);
        assertEquals(8, cache.size());
        assertTrue(cache.containsKey("phone0"));
        assertFalse(cache.containsKey("phone1"));
        assertTrue(cache.containsKey("ninth"));
    }

    @Test
    void updatingAKnownPhonePushesNothingOut() {
        var cache = new PhoneCache<Integer>();
        for (int i = 0; i < PhoneCache.MOST; i++) cache.put("phone" + i, i);
        cache.put("phone3", 33);
        assertEquals(8, cache.size());
        assertEquals(33, cache.get("phone3"));
    }
}
