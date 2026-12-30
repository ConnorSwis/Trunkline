package dev.trunkline.core.router;

import dev.trunkline.core.addr.DeviceId;
import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.persist.Tree;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * What one router prefers among its neighbouring routers: an extra cost, or not at all. Called under the engine
 * lock.
 *
 * <p>Owner: carrier (internet contract section 7).
 */
public final class Preferences {
    public static final int MAX_PEERS = 32;
    public static final int MAX_COST = 1000;

    public record Peer(DeviceId id, int cost, boolean suspended) {
    }

    private final Map<DeviceId, Peer> peers = new TreeMap<>();
    private final Runnable changed;

    public Preferences() {
        this(() -> {
        });
    }

    /** @param changed run after a preference really changed; reading runs nothing. */
    public Preferences(Runnable changed) {
        this.changed = changed;
    }

    /** 0 for a neighbour with no preference. */
    public int cost(DeviceId neighbour) {
        var peer = peers.get(neighbour);
        return peer == null ? 0 : peer.cost();
    }

    /** A suspended neighbour is not routed to, nor carried. */
    public boolean suspended(DeviceId neighbour) {
        var peer = peers.get(neighbour);
        return peer != null && peer.suspended();
    }

    /** Cost 0 and not suspended removes the preference. */
    public void set(DeviceId neighbour, int cost, boolean suspended) {
        if (cost < 0 || cost > MAX_COST) throw new NetException("invalid", "cost is 0.." + MAX_COST);
        if (cost == 0 && !suspended) {
            if (peers.remove(neighbour) != null) changed.run();
            return;
        }
        if (peers.size() >= MAX_PEERS && !peers.containsKey(neighbour)) {
            throw new NetException("limit", "at most " + MAX_PEERS + " routers with a preference");
        }
        var peer = new Peer(neighbour, cost, suspended);
        if (!peer.equals(peers.put(neighbour, peer))) changed.run();
    }

    public List<Peer> peers() {
        return List.copyOf(peers.values());
    }

    public Tree save() {
        var list = new ArrayList<Tree>();
        for (var peer : peers.values()) {
            list.add(new Tree().put("id", peer.id().toString()).put("cost", (long) peer.cost())
                    .put("suspended", peer.suspended() ? 1L : 0L));
        }
        return new Tree().put("peers", list);
    }

    public void load(Tree tree) {
        peers.clear();
        if (!tree.has("peers")) return;
        for (var entry : tree.getTrees("peers")) {
            var id = DeviceId.parse(entry.getString("id"));
            peers.put(id, new Peer(id, entry.getInt("cost"), entry.getLong("suspended") != 0));
        }
    }
}
