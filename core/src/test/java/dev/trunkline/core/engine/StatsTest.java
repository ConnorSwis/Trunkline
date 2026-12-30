package dev.trunkline.core.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class StatsTest {
    private final AtomicLong now = new AtomicLong(1000);
    private final Stats stats = new Stats(now::get);

    @Test
    void countersAndPayloadsAddUpAndResetKeepsRegistrations() {
        stats.count("a.b", 2);
        stats.count("a.b", 3);
        stats.payload("note", true, 10);
        stats.payload("note", true, 30);
        stats.payload("note_ask", false, 8);
        stats.register("x", () -> List.of(new Stats.Gauge("x.q", 1, 16, "count")));
        now.set(3500);
        var snapshot = stats.snapshot();
        assertEquals(5, snapshot.counters().get("a.b"));
        assertEquals(2, snapshot.counters().get("s2c.note.packets"));
        assertEquals(40, snapshot.counters().get("s2c.note.bytes"));
        assertEquals(8, snapshot.counters().get("c2s.note_ask.bytes"));
        assertEquals(2500, snapshot.periodMillis());
        assertEquals("x.q", snapshot.sections().getFirst().gauges().getFirst().id());

        stats.reset();
        var after = stats.snapshot();
        assertTrue(after.counters().isEmpty(), after.counters().toString());
        assertEquals(1, after.sections().size());
        assertEquals(0, after.periodMillis());
    }

    @Test
    void timingsCoverTheLastSamplesAndCanBeTurnedOff() {
        for (int i = 1; i <= Stats.SAMPLES + 100; i++) stats.time("part", i);
        var timing = stats.snapshot().timings().getFirst();
        assertEquals(Stats.SAMPLES + 100, timing.count());
        assertEquals(Stats.SAMPLES + 100, timing.maxNanos());
        assertEquals(Stats.SAMPLES + 100 - 12, timing.p99Nanos());
        assertEquals((101 + Stats.SAMPLES + 100) / 2, timing.avgNanos());

        stats.timings(false);
        stats.time("part", 5);
        assertTrue(stats.snapshot().timings().isEmpty());
    }

    @Test
    void namesAreBoundedAndOneFailingSectionDoesNotHideTheOthers() {
        for (int i = 0; i < Stats.MAX_COUNTERS + 50; i++) stats.count("c" + i, 1);
        stats.register("bad", () -> {
            throw new IllegalStateException("no");
        });
        stats.register("good", () -> List.of());
        var snapshot = stats.snapshot();
        assertEquals(Stats.MAX_COUNTERS, snapshot.counters().size());
        assertEquals(List.of("good"), snapshot.sections().stream().map(Stats.Section::name).toList());
    }
}
