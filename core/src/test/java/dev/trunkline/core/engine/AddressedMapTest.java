package dev.trunkline.core.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.trunkline.core.addr.Ip4;
import java.util.HashMap;
import java.util.Objects;
import java.util.Random;
import org.junit.jupiter.api.Test;

class AddressedMapTest {
    private record Two(Ip4 a, Ip4 b) {
    }

    @Test
    void saysWhatALookThroughAllValuesWouldSay() {
        var map = new AddressedMap<Integer, Two>(Two::a, Two::b);
        var plain = new HashMap<Integer, Two>();
        var random = new Random(7);
        for (int step = 0; step < 20_000; step++) {
            int key = random.nextInt(30);
            if (random.nextInt(3) == 0) {
                map.remove(key);
                plain.remove(key);
            } else {
                var value = new Two(address(random), address(random));
                map.put(key, value);
                plain.put(key, value);
            }
            var asked = address(random);
            if (asked == null) continue;
            assertEquals(plain.values().stream().anyMatch(v -> Objects.equals(asked, v.a) || Objects.equals(asked, v.b)),
                    map.holds(asked), "after step " + step);
            assertEquals(plain.size(), map.size());
        }
    }

    private static Ip4 address(Random random) {
        int n = random.nextInt(40);
        return n == 0 ? null : new Ip4(n);
    }
}
