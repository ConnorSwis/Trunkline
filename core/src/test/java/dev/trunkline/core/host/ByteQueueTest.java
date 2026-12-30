package dev.trunkline.core.host;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Random;
import org.junit.jupiter.api.Test;

class ByteQueueTest {
    @Test
    void memoryIsTakenOnlyAsDataArrivesAndNothingIsLost() {
        var queue = new ByteQueue(32 * 1024);
        assertTrue(queue.allocated() <= 1024, "allocated " + queue.allocated());
        assertEquals(32 * 1024, queue.free());
        var random = new Random(3);
        var data = new byte[100_000];
        random.nextBytes(data);
        var out = new java.io.ByteArrayOutputStream();
        int written = 0;
        while (out.size() < data.length) {
            written += queue.write(data, written, Math.min(data.length - written, random.nextInt(9000)));
            out.writeBytes(queue.read(random.nextInt(5000)));
        }
        assertArrayEquals(data, out.toByteArray());
        assertTrue(queue.allocated() <= 32 * 1024);
    }
}
