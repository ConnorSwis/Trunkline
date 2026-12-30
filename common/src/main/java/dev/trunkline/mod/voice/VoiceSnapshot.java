package dev.trunkline.mod.voice;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Who may hear whom right now. Immutable: the server thread publishes it and the voice packet thread only reads
 * it, so that thread never touches the world or the network.
 */
public record VoiceSnapshot(Map<UUID, List<Route>> routes, Map<UUID, VoiceWorld.Where> players) {
    public static final VoiceSnapshot EMPTY = new VoiceSnapshot(Map.of(), Map.of());

    /**
     * One direction of one call. {@code channel} is fresh for this call and speaker (null for a
     * speakerphone, which has its own). A {@code silent} route
     * (muted, or the network path is gone) carries only end-of-talk packets, which hold no audio. If
     * {@code speakerphone} is not null, audio goes to that source instead of to {@code listener}.
     */
    public record Route(int speakerHost, int listenerHost, UUID listener, UUID channel, boolean silent,
            Object speakerphone) {
    }

    public List<Route> from(UUID speaker) {
        return routes.getOrDefault(speaker, List.of());
    }

    /** Whether two players are in one dimension and at most {@code distance} apart. */
    public boolean near(UUID a, UUID b, double distance) {
        var first = players.get(a);
        var second = players.get(b);
        if (first == null || second == null || !first.dim().equals(second.dim())) return false;
        double x = first.x() - second.x(), y = first.y() - second.y(), z = first.z() - second.z();
        return x * x + y * y + z * z <= distance * distance;
    }

    /** Without any route that involves this telephone. */
    VoiceSnapshot without(int hostId) {
        return edit(hostId, true);
    }

    /** With this telephone's own voice withheld. */
    VoiceSnapshot muted(int hostId) {
        return edit(hostId, false);
    }

    private VoiceSnapshot edit(int hostId, boolean remove) {
        var out = new HashMap<UUID, List<Route>>();
        routes.forEach((speaker, list) -> {
            var kept = new ArrayList<Route>();
            for (var route : list) {
                if (remove && (route.speakerHost() == hostId || route.listenerHost() == hostId)) continue;
                if (!remove && route.speakerHost() == hostId) {
                    route = new Route(route.speakerHost(), route.listenerHost(), route.listener(), route.channel(),
                            true, route.speakerphone());
                }
                kept.add(route);
            }
            if (!kept.isEmpty()) out.put(speaker, List.copyOf(kept));
        });
        return new VoiceSnapshot(Map.copyOf(out), players);
    }
}
