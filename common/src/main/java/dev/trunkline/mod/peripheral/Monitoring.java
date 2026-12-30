package dev.trunkline.mod.peripheral;

import dev.trunkline.core.engine.LinkStats;
import java.util.LinkedHashMap;
import java.util.Map;

/** How the counters of one subject look in Lua. Owner: carrier. */
final class Monitoring {
    private Monitoring() {
    }

    /** {@code {since, minutes={...}, changes={...}}}; call under the engine lock. */
    static Map<String, Object> table(LinkStats stats, LinkStats.Key key, int minutes) {
        var out = new LinkedHashMap<String, Object>();
        out.put("since", stats.since(key));
        out.put("minutes", stats.minutes(key, minutes).stream().map(m -> {
            var row = new LinkedHashMap<String, Object>();
            row.put("at", m.at());
            row.put("up", m.up());
            row.put("down", m.down());
            row.put("packets", m.packets());
            row.put("queueDrops", m.queueDrops());
            row.put("serviceDrops", m.serviceDrops());
            row.put("rateDrops", m.rateDrops());
            row.put("lossDrops", m.lossDrops());
            row.put("otherDrops", m.otherDrops());
            return row;
        }).toList());
        out.put("changes", stats.changes(key).stream()
                .map(c -> Map.<String, Object>of("at", c.at(), "up", c.up())).toList());
        return out;
    }
}
