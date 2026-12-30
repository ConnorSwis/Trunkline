package dev.trunkline.core.engine;

import dev.trunkline.core.addr.DeviceId;
import dev.trunkline.core.addr.Ip4;
import dev.trunkline.core.graph.NodePos;
import dev.trunkline.core.phone.Introduce;
import java.util.LinkedHashMap;

/**
 * Telephone calls to a card without service on a closed network. A router lets such a card exchange datagrams with
 * one caller only when an exchange at a free address, which the card itself has written to, names that caller.
 * Nothing else is opened and nothing is charged for it. Engine lock held.
 *
 * <p>The exchange names whoever the card's owner likes, so what an opened way carries is bounded to what call
 * signalling needs (audio does not cross the network): a card has few ways and one small byte budget for all of
 * them, and a way ends after a fixed time unless the exchange introduces the call again. What goes beyond is
 * metered like any other traffic.
 */
final class Introductions {
    /** How long after its last datagram to the exchange a card still takes its word, in ticks. */
    static final long CONTACT_TICKS = 24000;
    /** How long an opened way stays without a datagram, in ticks. A call sends one every few seconds. */
    static final long IDLE_TICKS = 2400;
    /** How long a way lasts at most after it was introduced, however busy. */
    static final long LIFETIME_TICKS = 144000;
    /** The largest datagram: the most a signalling message may be. */
    static final int MAX_BYTES = 8192;
    /** What one card may move over its ways: sustained, and at once. */
    static final int BYTES_PER_SECOND = 512;
    static final int BURST_BYTES = 16384;
    static final int WAYS_PER_CARD = 4;
    static final int MAX_ENTRIES = 1024;

    private record Contact(NodePos router, DeviceId card, Ip4 exchange, int port) {
    }

    private record Way(NodePos router, DeviceId card, int cardPort, Ip4 peer, int peerPort) {
    }

    private record Card(NodePos router, DeviceId card) {
    }

    private record Until(long idle, long end) {
    }

    private record Budget(double bytes, long at) {
    }

    private final LinkedHashMap<Contact, Long> contacts = new LinkedHashMap<>();
    private final LinkedHashMap<Way, Until> ways = new LinkedHashMap<>();
    private final LinkedHashMap<Card, Budget> budgets = new LinkedHashMap<>();

    /** A card wrote to a free address. */
    void wrote(NodePos router, DeviceId card, Ip4 to, int port, long now) {
        keep(contacts, new Contact(router, card, to, port), now + CONTACT_TICKS);
    }

    /** A datagram from a free address, really from that side, is about to reach a card. */
    void heard(NodePos router, DeviceId card, Packet packet, long now) {
        var until = contacts.get(new Contact(router, card, packet.src, packet.srcPort));
        if (until == null || now >= until) return;
        var introduced = Introduce.parse(packet.data);
        if (introduced == null) return;
        keep(ways, new Way(router, card, packet.dstPort, introduced.caller(), introduced.port()),
                new Until(now + IDLE_TICKS, now + LIFETIME_TICKS));
        // The oldest of this card go first. The budget stays: introducing again buys no bytes.
        var own = ways.keySet().stream().filter(w -> w.router().equals(router) && w.card().equals(card)).toList();
        for (int i = 0; i < own.size() - WAYS_PER_CARD; i++) ways.remove(own.get(i));
    }

    /**
     * Whether a datagram of {@code bytes} between the card's port and the peer may pass as one of an introduced
     * call; if so it is taken from the card's budget and the way stays open.
     */
    boolean open(NodePos router, DeviceId card, int cardPort, Ip4 peer, int peerPort, int bytes, long now) {
        var way = new Way(router, card, cardPort, peer, peerPort);
        var until = ways.get(way);
        if (until == null || now >= until.idle() || now >= until.end() || bytes > MAX_BYTES) return false;
        var key = new Card(router, card);
        var had = budgets.get(key);
        double left = had == null ? BURST_BYTES
                : Math.min(BURST_BYTES, had.bytes() + (now - had.at()) * (BYTES_PER_SECOND / 20.0));
        if (left < bytes) return false;
        keep(budgets, key, new Budget(left - bytes, now));
        ways.put(way, new Until(now + IDLE_TICKS, until.end()));
        return true;
    }

    /**
     * Whether a way at this router is open for the call between these two addresses, whichever end its card is.
     * Asked for the audio of a call; nothing is taken and nothing is kept open by asking.
     */
    boolean between(NodePos router, Ip4 from, Ip4 to, int toPort, long now) {
        for (var entry : ways.entrySet()) {
            var way = entry.getKey();
            if (!way.router().equals(router) || now >= entry.getValue().idle() || now >= entry.getValue().end()) {
                continue;
            }
            if (way.peer().equals(to) && way.peerPort() == toPort || way.peer().equals(from) && way.cardPort() == toPort) {
                return true;
            }
        }
        return false;
    }

    private static <K, V> void keep(LinkedHashMap<K, V> map, K key, V value) {
        map.remove(key);
        map.put(key, value);
        if (map.size() > MAX_ENTRIES) map.remove(map.keySet().iterator().next());
    }
}
