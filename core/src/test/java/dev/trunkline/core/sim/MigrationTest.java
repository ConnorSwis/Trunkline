package dev.trunkline.core.sim;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import dev.trunkline.core.engine.NetEngine;
import dev.trunkline.core.engine.NetLimits;
import dev.trunkline.core.persist.Migrations;
import dev.trunkline.core.persist.PersistException;
import dev.trunkline.core.persist.Tree;
import java.util.List;
import org.junit.jupiter.api.Test;

class MigrationTest {
    @Test
    void stepsRunInOrderOneAtATime() {
        var migrations = new Migrations(List.of(
                t -> t.put("trail", t.getString("trail") + "a"),
                t -> t.put("trail", t.getString("trail") + "b")));
        assertEquals(3, migrations.currentVersion());
        assertEquals("ab", migrations.upgrade(migrations.header().put("version", 1L).put("trail", ""))
                .getString("trail"));
        assertEquals("b", migrations.upgrade(migrations.header().put("version", 2L).put("trail", ""))
                .getString("trail"));
        var current = migrations.header().put("trail", "");
        assertEquals("", migrations.upgrade(current).getString("trail"));
        for (long bad : new long[] { 0, -1, 4 }) {
            assertThrows(PersistException.class, () -> migrations.upgrade(migrations.header().put("version", bad)));
        }
    }

    @Test
    void aSaveOfAnEarlierVersionIsRefusedByItsHeader() {
        var sim = new Sim();
        sim.lan(1);
        assertEquals(1, sim.engine.save().getLong("version"));
        for (long version : new long[] { 1, 9 }) {
            var old = new Tree().put("version", version).put("now", 5L);
            var error = assertThrows(PersistException.class,
                    () -> NetEngine.load(new NetLimits(), 0, (h, n, a) -> {
                    }, old));
            assertEquals(Migrations.EARLIER, error.getMessage());
            assertEquals(2, old.asMap().size(), "the stored tree is not modified");
        }
    }
}
