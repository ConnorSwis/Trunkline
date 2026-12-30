package dev.trunkline.mod.peripheral;

import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.graph.Face;
import dev.trunkline.mod.gui.screen.DeviceRow;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** The lists of devices which routers and switches give. */
final class DeviceTables {
    static final int PAGE = 64;

    private DeviceTables() {
    }

    /** A row as the screens have it; {@code side} is -1 where it says nothing. */
    static Map<String, Object> row(DeviceRow row, int side) {
        var out = new LinkedHashMap<String, Object>();
        out.put("deviceId", row.id());
        out.put("kind", row.kind().name().toLowerCase(Locale.ROOT));
        if (side >= 0) out.put("side", Face.values()[side].name().toLowerCase(Locale.ROOT));
        if (!row.address().isEmpty()) out.put("address", row.address());
        if (!row.name().isEmpty()) out.put("name", row.name());
        if (!row.label().isEmpty()) out.put("label", row.label());
        if (row.computer() >= 0) out.put("computer", row.computer());
        if (!row.reserved().isEmpty()) out.put("reserved", row.reserved());
        out.put("blocked", row.blocked());
        out.put("online", row.online());
        out.put("attached", row.attached());
        out.put("rxBytes", row.rxBytes());
        out.put("txBytes", row.txBytes());
        return out;
    }

    /** {@code {devices, page, pages, total}}; page 1 is the first. */
    static Map<String, Object> page(List<Map<String, Object>> rows, int page) {
        int pages = Math.max(1, (rows.size() + PAGE - 1) / PAGE);
        if (page < 1 || page > pages) throw new NetException("invalid", "there are pages 1 to " + pages);
        var out = new LinkedHashMap<String, Object>();
        out.put("devices", List.copyOf(rows.subList(Math.min(rows.size(), (page - 1) * PAGE),
                Math.min(rows.size(), page * PAGE))));
        out.put("page", page);
        out.put("pages", pages);
        out.put("total", rows.size());
        return out;
    }
}
