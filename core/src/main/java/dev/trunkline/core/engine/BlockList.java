package dev.trunkline.core.engine;

import dev.trunkline.core.addr.DeviceId;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * The devices an access point or tower refuses, with the name each had when it was blocked. Kept in the node
 * attribute {@link #ATTRIBUTE}, one {@code id name} entry per line, so that saved worlds need no new version: a
 * world without the attribute blocks nobody.
 */
public final class BlockList {
    public static final String ATTRIBUTE = "blocked";
    public static final int MAX = 64;

    private BlockList() {
    }

    /** Entries which cannot be read are skipped. */
    public static Map<DeviceId, String> parse(String text) {
        var out = new LinkedHashMap<DeviceId, String>();
        for (var line : text.split("\n")) {
            int space = line.indexOf(' ');
            try {
                if (!line.isEmpty()) {
                    out.put(DeviceId.parse(space < 0 ? line : line.substring(0, space)),
                            space < 0 ? "" : line.substring(space + 1));
                }
            } catch (IllegalArgumentException e) {
                // damaged entry
            }
        }
        return out;
    }

    public static String format(Map<DeviceId, String> blocked) {
        return blocked.entrySet().stream().map(e -> e.getKey() + " " + e.getValue().replace('\n', ' '))
                .collect(Collectors.joining("\n"));
    }
}
