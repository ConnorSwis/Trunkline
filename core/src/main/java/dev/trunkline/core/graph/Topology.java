package dev.trunkline.core.graph;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.BiPredicate;
import java.util.function.Predicate;

/**
 * Segments (broadcast domains) derived from a {@link NetGraph}. Cable runs collapse into links between
 * attachment points. Infrastructure (router ports and pass-through devices) forms the segments; a leaf joins
 * the nearest segment in reach and never bridges two of them.
 */
public final class Topology {
    public static final long WIRE_US = 500;
    public static final long RADIO_US = 10_000;
    public static final long BACKBONE_US = 20_000;

    private record Link(PortRef a, PortRef b, int distance, Edge edge) {
    }

    /** What joins two attachment points which follow each other on a {@link #path}. */
    public enum Join {
        CABLE, DIRECT, RADIO, BACKBONE, INSIDE
    }

    /** {@code attachments} is how many devices the cable run touches; two for every other join. */
    public record Edge(Join join, Medium medium, int attachments) {
    }

    private static final Edge DIRECT = new Edge(Join.DIRECT, Medium.FIBER, 2);
    private static final Edge RADIO = new Edge(Join.RADIO, Medium.NONE, 2);
    private static final Edge BACKBONE = new Edge(Join.BACKBONE, Medium.NONE, 2);
    /** Between the home network ports of one router: nothing to fill up. */
    private static final Edge INSIDE = new Edge(Join.INSIDE, Medium.NONE, 2);

    /** One broadcast domain. Members are in position order. */
    public static final class Segment {
        public final int id;
        public final List<PortRef> members = new ArrayList<>();
        /** Island (wired group) edges: island -> (island -> latency). An island is named by its first port. */
        private final Map<PortRef, Map<PortRef, Long>> islandEdges = new HashMap<>();
        private final Map<Pair, Long> latencyCache = new HashMap<>();

        private Segment(int id) {
            this.id = id;
        }
    }

    private record Pair(PortRef from, PortRef to) {
    }

    private record Reach(long latency, PortRef island) {
    }

    private final Map<PortRef, Segment> segments = new HashMap<>();
    private final Map<PortRef, PortRef> islands = new HashMap<>();
    private final Map<PortRef, Medium> media = new HashMap<>();
    private final Map<PortRef, Boolean> linked = new HashMap<>();
    private final List<Segment> all = new ArrayList<>();
    /** Direct links of the infrastructure, and the one link of each leaf; used to count traffic per device. */
    private final Map<PortRef, List<PortRef>> adjacent = new HashMap<>();
    private final Map<PortRef, PortRef> attachment = new HashMap<>();
    private final Map<PortRef, Map<PortRef, List<PortRef>>> pathCache = new HashMap<>();
    private int cachedPaths;
    private static final int PATH_CACHE = 4096;
    /** Radio and backbone links by position: what was joined without a cable, needed to take it apart again. */
    private final Map<NodePos, Set<NodePos>> wireless = new HashMap<>();
    private int nextSegment;
    private final Map<PortRef, Map<PortRef, Edge>> edges = new HashMap<>();
    /** Home routers and their provider face, -1 for none. */
    private final Map<NodePos, Integer> wans = new HashMap<>();
    /** Faces of a home router which lead to a provider and are not the chosen one, as a bit mask: joined to nothing. */
    private final Map<NodePos, Integer> streets = new HashMap<>();
    /** A part of up to this many nodes is rebuilt alone even if it is most of the graph. */
    private static final int ALWAYS_PARTIAL = 64;
    private static final BiPredicate<NodePos, NodePos> ANY_PAIR = (a, b) -> true;

    public Segment segmentOf(PortRef port) {
        return segments.get(port);
    }

    public List<Segment> segments() {
        return all;
    }

    /** Whether something (a cable, device, radio or backbone link) is connected to this port. */
    public boolean linked(PortRef port) {
        return linked.getOrDefault(port, false);
    }

    public Medium medium(PortRef port) {
        return media.getOrDefault(port, Medium.FIBER);
    }

    /** What joins two points which follow each other on a path, or null. */
    public Edge edge(PortRef a, PortRef b) {
        var from = edges.get(a);
        return from == null ? null : from.get(b);
    }

    /** The provider face of a home router, or -1 when it has none (or is not a home router). */
    public int wanFace(NodePos router) {
        return wans.getOrDefault(router, -1);
    }

    /** Faces of a home router which face a provider without being its provider face: no part of the home network. */
    public boolean streetFace(NodePos router, int face) {
        return (streets.getOrDefault(router, 0) & 1 << face) != 0;
    }

    private void join(PortRef a, PortRef b, Edge edge) {
        edges.computeIfAbsent(a, k -> new HashMap<>()).put(b, edge);
        edges.computeIfAbsent(b, k -> new HashMap<>()).put(a, edge);
    }

    private static boolean isHome(NodeSpec spec) {
        return spec.kind() == NodeKind.ROUTER && spec.attribute("role").equals("home");
    }

    /**
     * The face of a home router remembered to lead to a provider (attribute {@code street}, "position;face"), or -1.
     * One written for another place counts for nothing.
     */
    public static int rememberedStreet(NodeSpec router) {
        var text = router.attribute("street");
        int at = text.lastIndexOf(';');
        if (at < 0 || at != text.length() - 2 || !text.substring(0, at).equals(router.pos().toString())) return -1;
        int face = text.charAt(at + 1) - '0';
        return face >= 0 && face < 6 ? face : -1;
    }

    /** Whether this side of a node takes a connection. */
    static boolean connects(NodeSpec spec, Face face) {
        return spec.open(face);
    }

    /** Whether each face of the node is a port of its own. */
    private static boolean faced(NodeKind kind) {
        return kind == NodeKind.ROUTER;
    }

    private void connect(PortRef a, PortRef b) {
        adjacent.computeIfAbsent(a, k -> new ArrayList<>()).add(b);
        adjacent.computeIfAbsent(b, k -> new ArrayList<>()).add(a);
    }

    /**
     * The attachment points a frame passes from one member of a segment to another, both ends included: a
     * shortest path over the infrastructure.
     */
    public List<PortRef> path(PortRef from, PortRef to) {
        var fromHere = pathCache.get(from);
        var cached = fromHere == null ? null : fromHere.get(to);
        if (cached != null) return cached;
        var start = attachment.getOrDefault(from, from);
        var goal = attachment.getOrDefault(to, to);
        var previous = new HashMap<PortRef, PortRef>();
        previous.put(start, start);
        var queue = new ArrayList<PortRef>();
        queue.add(start);
        for (int i = 0; i < queue.size() && !previous.containsKey(goal); i++) {
            var at = queue.get(i);
            for (var next : adjacent.getOrDefault(at, List.of())) {
                if (previous.putIfAbsent(next, at) == null) queue.add(next);
            }
        }
        var path = new ArrayList<PortRef>();
        if (previous.containsKey(goal)) {
            for (var at = goal; ; at = previous.get(at)) {
                path.add(at);
                if (at.equals(start)) break;
            }
        }
        if (!start.equals(from)) path.add(from);
        java.util.Collections.reverse(path);
        if (!goal.equals(to)) path.add(to);
        if (cachedPaths >= PATH_CACHE) {
            pathCache.clear();
            cachedPaths = 0;
        }
        pathCache.computeIfAbsent(from, k -> new HashMap<>()).put(to, path);
        cachedPaths++;
        return path;
    }

    /** The infrastructure ports an infrastructure port is directly linked with. */
    public List<PortRef> neighbours(PortRef port) {
        return adjacent.getOrDefault(port, List.of());
    }

    /** The infrastructure port a leaf hangs on, or null. */
    public PortRef attachment(PortRef leaf) {
        return attachment.get(leaf);
    }

    /** Propagation latency between two members of one segment. */
    public long latencyUs(PortRef from, PortRef to) {
        var segment = segments.get(from);
        PortRef a = islands.get(from), b = islands.get(to);
        if (segment == null || a == null || b == null || Objects.equals(a, b)) return WIRE_US;
        return segment.latencyCache.computeIfAbsent(new Pair(a, b), key -> {
            var best = new HashMap<PortRef, Long>();
            var queue = new PriorityQueue<Reach>((x, y) -> x.latency != y.latency ? Long.compare(x.latency, y.latency)
                    : x.island.compareTo(y.island));
            queue.add(new Reach(WIRE_US, a));
            while (!queue.isEmpty()) {
                var next = queue.poll();
                if (best.putIfAbsent(next.island, next.latency) != null) continue;
                if (next.island.equals(b)) return next.latency;
                for (var edge : segment.islandEdges.getOrDefault(next.island, Map.of()).entrySet()) {
                    queue.add(new Reach(next.latency + edge.getValue(), edge.getKey()));
                }
            }
            return WIRE_US;
        });
    }

    public static int towerRange(NetGraph graph, NodeSpec tower, TopologyLimits limits) {
        var fixed = tower.attribute("range");
        if (!fixed.isEmpty()) return parseRange(fixed, limits.towerRange());
        if (tower.kind() == NodeKind.ACCESS_POINT) return limits.apRange();
        int masts = 0;
        var pos = tower.pos().offset(Face.UP);
        while (masts < limits.maxMasts() && graph.get(pos) != null && graph.get(pos).kind() == NodeKind.TOWER_MAST) {
            masts++;
            pos = pos.offset(Face.UP);
        }
        return limits.towerRange() + masts * limits.mastRange();
    }

    private static int parseRange(String text, int fallback) {
        try {
            return Math.clamp(Integer.parseInt(text), 1, 4096);
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static final class Union {
        int[] parent;

        Union(int size) {
            parent = new int[size];
            for (int i = 0; i < size; i++) parent[i] = i;
        }

        int find(int i) {
            while (parent[i] != i) i = parent[i] = parent[parent[i]];
            return i;
        }

        void union(int a, int b) {
            int x = find(a), y = find(b);
            if (x != y) parent[Math.max(x, y)] = Math.min(x, y);
        }
    }

    private static PortRef portOf(NodeSpec spec, Face face) {
        return new PortRef(spec.pos(), faced(spec.kind()) ? face.ordinal() : -1);
    }

    private static boolean isDevice(NodeSpec spec) {
        return spec.kind() != NodeKind.CABLE && spec.kind() != NodeKind.TOWER_MAST;
    }

    public static Topology build(NetGraph graph, TopologyLimits limits) {
        return build(graph, limits, ANY_PAIR);
    }

    /** {@code pairs} says whether two paired backbone terminals may be linked where they are. */
    public static Topology build(NetGraph graph, TopologyLimits limits, BiPredicate<NodePos, NodePos> pairs) {
        var cables = new ArrayList<NodeSpec>();
        var devices = new ArrayList<NodeSpec>();
        for (var spec : graph.nodes()) {
            if (spec.kind() == NodeKind.CABLE) cables.add(spec);
            else if (isDevice(spec)) devices.add(spec);
        }
        var t = new Topology();
        t.fill(graph, limits, pairs, cables, devices, port -> true);
        return t;
    }

    /**
     * The topology after the nodes at {@code changed} were added, replaced or removed: only the connected parts
     * which touch them are worked out again, the others are taken over. This one is not modified. Returns null
     * when that is not worth it (more than half of the graph is touched) or cannot be trusted; the caller then
     * builds everything.
     */
    public Topology update(NetGraph graph, TopologyLimits limits, BiPredicate<NodePos, NodePos> pairs,
            Set<NodePos> changed) {
        // A router's faces are networks of their own, so what is walked is one face of a router, not all of it.
        var seeds = new TreeSet<PortRef>();
        for (var pos : changed) {
            seed(graph, seeds, pos, null);
            for (var face : Face.ALL) seed(graph, seeds, pos.offset(face), face.opposite());
            seedRoundCorners(graph, seeds, pos);
            // A mast column belongs to the tower under it, whose range it changes.
            var below = pos.offset(Face.DOWN);
            while (graph.get(below) != null && graph.get(below).kind() == NodeKind.TOWER_MAST) {
                below = below.offset(Face.DOWN);
            }
            if (graph.get(below) != null && graph.get(below).kind() == NodeKind.TOWER) seeds.add(PortRef.device(below));
        }
        for (var key : List.copyOf(seeds)) {
            for (var peer : wireless.getOrDefault(key.pos(), Set.of())) seeds.add(PortRef.device(peer));
        }

        int most = Math.max(ALWAYS_PARTIAL, graph.size() / 2);
        var reached = new HashSet<PortRef>();
        var found = new ArrayList<PortRef>();
        for (var key : seeds) {
            var spec = graph.get(key.pos());
            if (spec == null || spec.kind() == NodeKind.TOWER_MAST) continue;
            // A face seeded for a node which is no router, or the other way round, is not there.
            if (faced(spec.kind()) == (key.face() >= 0) && reached.add(key)) found.add(key);
        }
        for (int i = 0; i < found.size(); i++) {
            if (found.size() > most) return null;
            var at = found.get(i);
            var spec = graph.get(at.pos());
            if (spec.kind() == NodeKind.CABLE) {
                for (var side : strands(spec)) {
                    for (var link : Wires.of(graph::get, spec, side)) {
                        var next = portOf(link.other(), link.face());
                        if (reached.add(next)) found.add(next);
                    }
                }
            } else if (spec.kind() != NodeKind.TOWER_MAST) {
                for (var link : Wires.machine(graph::get, spec)) {
                    if (at.face() >= 0 && link.toward().ordinal() != at.face()) continue;
                    var next = portOf(link.other(), link.face());
                    if (reached.add(next)) found.add(next);
                }
            }
            // The home network joins the faces of its router: they are worked out together.
            if (isHome(spec)) {
                for (var face : Face.ALL) {
                    var next = portOf(spec, face);
                    if (spec.open(face) && reached.add(next)) found.add(next);
                }
            }
            if (spec.kind() == NodeKind.TOWER) {
                for (var pos : graph.ofKind(NodeKind.TOWER)) {
                    var next = PortRef.device(pos);
                    if (!reached.contains(next) && radioLinked(graph, limits, spec, graph.get(pos))) {
                        reached.add(next);
                        found.add(next);
                    }
                }
            } else if (spec.kind() == NodeKind.BACKBONE) {
                var other = partner(graph, limits, pairs, spec);
                if (other != null && reached.add(PortRef.device(other.pos()))) found.add(PortRef.device(other.pos()));
            }
        }
        if (found.size() > most) return null;

        var gone = new HashSet<>(reached);
        for (var pos : changed) {
            gone.add(PortRef.device(pos));
            for (var face : Face.ALL) gone.add(new PortRef(pos, face.ordinal()));
        }
        var t = new Topology();
        t.nextSegment = nextSegment;
        for (var segment : all) {
            boolean dropped = gone.contains(segment.members.getFirst());
            for (var member : segment.members) {
                // Parts which were one and are not both looked at again would be left stale.
                if (gone.contains(member) != dropped) return null;
            }
            if (!dropped) t.all.add(segment);
        }
        keep(segments, t.segments, gone);
        keep(islands, t.islands, gone);
        keep(media, t.media, gone);
        keep(linked, t.linked, gone);
        keep(adjacent, t.adjacent, gone);
        keep(attachment, t.attachment, gone);
        keep(edges, t.edges, gone);
        wans.forEach((pos, face) -> {
            if (!gone.contains(new PortRef(pos, 0))) t.wans.put(pos, face);
        });
        streets.forEach((pos, faces) -> {
            if (!gone.contains(new PortRef(pos, 0))) t.streets.put(pos, faces);
        });
        wireless.forEach((pos, peers) -> {
            if (!gone.contains(PortRef.device(pos))) t.wireless.put(pos, peers);
        });

        var cables = new ArrayList<NodeSpec>();
        var devices = new ArrayList<NodeSpec>();
        var listed = new HashSet<NodePos>();
        found.sort((a, b) -> a.pos().compareTo(b.pos()));
        for (var at : found) {
            if (!listed.add(at.pos())) continue;
            var spec = graph.get(at.pos());
            (spec.kind() == NodeKind.CABLE ? cables : devices).add(spec);
        }
        t.fill(graph, limits, pairs, cables, devices, reached::contains);
        return t;
    }

    /** Adds the node, or of a router the one face {@code face} (null: all of them), to be walked from. */
    private static void seed(NetGraph graph, Set<PortRef> seeds, NodePos pos, Face face) {
        var spec = graph.get(pos);
        if (spec == null) return;
        if (!faced(spec.kind())) {
            seeds.add(PortRef.device(pos));
            return;
        }
        for (var each : Face.ALL) {
            if ((face == null || face == each) && spec.open(each)) seeds.add(new PortRef(pos, each.ordinal()));
        }
    }

    /**
     * A patch cable also links across an edge: round the corner of a block, or up into a machine. What lies so to a
     * changed position is looked at too.
     */
    private static void seedRoundCorners(NetGraph graph, Set<PortRef> seeds, NodePos pos) {
        for (var a : Face.ALL) {
            for (var b : Face.ALL) {
                if (a.ordinal() / 2 >= b.ordinal() / 2) continue;
                var at = pos.offset(a).offset(b);
                var spec = graph.get(at);
                if (spec == null) continue;
                if (Wires.isWire(spec) || (a == Face.UP || b == Face.UP) && isDevice(spec)) {
                    seed(graph, seeds, at, null);
                }
            }
        }
    }

    /** The wires of one cable block: the sides of a patch cable's pieces, or -1 for any other cable. */
    private static int[] strands(NodeSpec cable) {
        if (!Wires.isWire(cable)) return new int[] { -1 };
        int mask = Wires.sides(cable);
        var out = new int[Integer.bitCount(mask)];
        for (int side = 0, i = 0; side < Face.ALL.length; side++) {
            if ((mask & 1 << side) != 0) out[i++] = side;
        }
        return out;
    }

    /** The number of one wire among those of all cables, given the number of its block's first. */
    private static int vertex(Map<NodePos, Integer> number, NodeSpec cable, int side) {
        int first = number.get(cable.pos());
        return side < 0 ? first : first + Integer.bitCount(Wires.sides(cable) & (1 << side) - 1);
    }

    private static <T> void keep(Map<PortRef, T> from, Map<PortRef, T> to, Set<PortRef> gone) {
        from.forEach((port, value) -> {
            if (!gone.contains(port)) to.put(port, value);
        });
    }

    private static boolean radioLinked(NetGraph graph, TopologyLimits limits, NodeSpec a, NodeSpec b) {
        return !a.pos().equals(b.pos()) && a.attribute("channel").equals(b.attribute("channel"))
                && a.attribute("key").equals(b.attribute("key"))
                && a.pos().distance(b.pos()) <= Math.min(towerRange(graph, a, limits), towerRange(graph, b, limits));
    }

    /** The other end of a backbone terminal's link, or null. */
    private static NodeSpec partner(NetGraph graph, TopologyLimits limits, BiPredicate<NodePos, NodePos> pairs,
            NodeSpec spec) {
        var text = spec.attribute("pair");
        if (!limits.backboneEnabled() || text.isEmpty()) return null;
        NodePos at;
        try {
            at = NodePos.parse(text);
        } catch (IllegalArgumentException e) {
            return null;
        }
        var other = graph.get(at);
        if (other == null || other.kind() != NodeKind.BACKBONE || at.equals(spec.pos())
                || !text.equals(at.toString()) || !other.attribute("pair").equals(spec.pos().toString())) {
            return null;
        }
        boolean first = spec.pos().compareTo(at) < 0;
        return pairs.test(first ? spec.pos() : at, first ? at : spec.pos()) ? other : null;
    }

    /**
     * Adds the segments of a set of nodes which nothing outside it connects to: the whole graph, or some of its
     * connected parts. Both lists are in position order, which fixes every choice between equals.
     */
    private void fill(NetGraph graph, TopologyLimits limits, BiPredicate<NodePos, NodePos> pairs,
            List<NodeSpec> cables, List<NodeSpec> devices, Predicate<PortRef> included) {
        var t = this;
        var ports = new TreeMap<PortRef, NodeSpec>();
        var links = new ArrayList<Link>();

        // Wires are numbered and their neighbours looked up once; every search after that works on arrays.
        var number = new HashMap<NodePos, Integer>();
        var wires = new ArrayList<NodeSpec>(cables.size());
        var sides = new ArrayList<Integer>(cables.size());
        for (var spec : cables) {
            number.put(spec.pos(), wires.size());
            for (var side : strands(spec)) {
                wires.add(spec);
                sides.add(side);
            }
        }
        var next = new int[wires.size()][];
        var beside = new HashMap<Integer, List<PortRef>>();
        var found = new int[32];
        for (int i = 0; i < wires.size(); i++) {
            int count = 0;
            for (var link : Wires.of(graph::get, wires.get(i), sides.get(i))) {
                if (link.other().kind() == NodeKind.CABLE) {
                    found[count++] = vertex(number, link.other(), link.otherSide());
                } else {
                    beside.computeIfAbsent(i, k -> new ArrayList<>(2)).add(portOf(link.other(), link.face()));
                }
            }
            next[i] = Arrays.copyOf(found, count);
        }

        // Cable components, so that short ones need no distance search.
        var component = new int[wires.size()];
        Arrays.fill(component, -1);
        var componentSize = new ArrayList<Integer>();
        // A cable which was a Network Terminal ended a run there, so its cable may be that much longer.
        var componentRuns = new ArrayList<Integer>();
        var queue = new int[wires.size()];
        for (int first = 0; first < wires.size(); first++) {
            if (component[first] >= 0) continue;
            int id = componentSize.size(), head = 0, size = 0;
            queue[size++] = first;
            component[first] = id;
            while (head < size) {
                for (int other : next[queue[head++]]) {
                    if (component[other] < 0) {
                        component[other] = id;
                        queue[size++] = other;
                    }
                }
            }
            componentSize.add(size);
            int runs = 1;
            for (int i = 0; i < size; i++) {
                if (!wires.get(queue[i]).attribute("repeats").isEmpty()) runs++;
            }
            componentRuns.add(runs);
        }

        // Device faces: direct neighbours and the wires they touch.
        var componentPorts = new TreeMap<Integer, TreeMap<PortRef, List<Integer>>>();
        for (var spec : devices) {
            if (faced(spec.kind())) {
                for (var face : Face.ALL) {
                    if (connects(spec, face) && included.test(portOf(spec, face))) ports.put(portOf(spec, face), spec);
                }
            } else {
                ports.put(PortRef.device(spec.pos()), spec);
            }
            for (var link : Wires.machine(graph::get, spec)) {
                var port = portOf(spec, link.toward());
                if (!included.test(port)) continue;
                var other = link.other();
                t.linked.put(port, true);
                if (other.kind() == NodeKind.CABLE) {
                    int wire = vertex(number, other, link.otherSide());
                    componentPorts.computeIfAbsent(component[wire], c -> new TreeMap<>())
                            .computeIfAbsent(port, p -> new ArrayList<>()).add(wire);
                    t.media.merge(port, other.medium(), (a, b) -> a == Medium.FIBER ? a : b);
                } else {
                    var peer = portOf(other, link.face());
                    if (port.compareTo(peer) < 0) links.add(new Link(port, peer, 0, DIRECT));
                }
            }
        }

        // Collapse cable runs into links. A long run is first searched from its infrastructure only, which finds
        // every leaf that can reach any; only the leaves which reach none are then searched from, for each other.
        var distance = new int[wires.size()];
        var longRuns = new ArrayList<Map.Entry<Integer, TreeMap<PortRef, List<Integer>>>>();
        for (var entry : componentPorts.entrySet()) {
            var members = entry.getValue();
            if (members.size() < 2) continue;
            var first = wires.get(members.firstEntry().getValue().getFirst());
            int run = limits.run(first.medium()) * componentRuns.get(entry.getKey());
            var edge = new Edge(Join.CABLE, first.medium(), members.size());
            if (componentSize.get(entry.getKey()) <= run) {
                var list = new ArrayList<>(members.keySet());
                // All in reach of each other: link infrastructure together and everything to the first of it.
                for (int i = 0; i < list.size(); i++) {
                    for (int j = i + 1; j < list.size(); j++) {
                        if (isLeaf(ports, list.get(i)) && isLeaf(ports, list.get(j)) && i > 0) continue;
                        links.add(new Link(list.get(i), list.get(j), 1, edge));
                    }
                }
                continue;
            }
            longRuns.add(entry);
            for (var from : members.entrySet()) {
                if (isLeaf(ports, from.getKey())) continue;
                for (var hit : reach(from, run, next, beside, distance, queue)) {
                    if (from.getKey().compareTo(hit.getKey()) < 0 || isLeaf(ports, hit.getKey())) {
                        links.add(new Link(from.getKey(), hit.getKey(), hit.getValue(), edge));
                    }
                }
            }
        }
        // A leaf may lie at several runs, so this is known only once all of them have been looked at.
        var served = new HashSet<PortRef>();
        for (var link : links) {
            boolean leafA = isLeaf(ports, link.a), leafB = isLeaf(ports, link.b);
            if (leafA != leafB && ports.containsKey(link.a) && ports.containsKey(link.b)) {
                served.add(leafA ? link.a : link.b);
            }
        }
        for (var entry : longRuns) {
            var members = entry.getValue();
            var medium = wires.get(members.firstEntry().getValue().getFirst()).medium();
            int run = limits.run(medium) * componentRuns.get(entry.getKey());
            var edge = new Edge(Join.CABLE, medium, members.size());
            for (var from : members.entrySet()) {
                if (!isLeaf(ports, from.getKey()) || served.contains(from.getKey())) continue;
                for (var hit : reach(from, run, next, beside, distance, queue)) {
                    if (from.getKey().compareTo(hit.getKey()) < 0 && isLeaf(ports, hit.getKey())
                            && !served.contains(hit.getKey())) {
                        links.add(new Link(from.getKey(), hit.getKey(), hit.getValue(), edge));
                    }
                }
            }
        }

        // Radio backhaul between towers, and paired backbone terminals.
        var radio = new ArrayList<Link>();
        var backbone = new ArrayList<Link>();
        var towers = new ArrayList<NodeSpec>();
        for (var spec : devices) {
            if (spec.kind() == NodeKind.TOWER) towers.add(spec);
            if (spec.kind() == NodeKind.BACKBONE) {
                var other = partner(graph, limits, pairs, spec);
                if (other != null && spec.pos().compareTo(other.pos()) < 0) {
                    backbone.add(new Link(PortRef.device(spec.pos()), PortRef.device(other.pos()), 0, BACKBONE));
                }
            }
        }
        for (int i = 0; i < towers.size(); i++) {
            for (int j = i + 1; j < towers.size(); j++) {
                NodeSpec a = towers.get(i), b = towers.get(j);
                if (radioLinked(graph, limits, a, b)) {
                    radio.add(new Link(PortRef.device(a.pos()), PortRef.device(b.pos()), 0, RADIO));
                }
            }
        }

        // Union infrastructure, then attach leaves.
        var index = new HashMap<PortRef, Integer>();
        var list = new ArrayList<>(ports.keySet());
        for (int i = 0; i < list.size(); i++) index.put(list.get(i), i);
        var wired = new Union(list.size());
        var whole = new Union(list.size());
        var infrastructureLinked = new HashSet<PortRef>();
        var nearest = new TreeMap<PortRef, Link>();
        for (var link : links) {
            Integer a = index.get(link.a), b = index.get(link.b);
            if (a == null || b == null) continue;
            boolean leafA = isLeaf(ports, link.a), leafB = isLeaf(ports, link.b);
            if (!leafA && !leafB) {
                t.connect(link.a, link.b);
                t.join(link.a, link.b, link.edge);
                wired.union(a, b);
                whole.union(a, b);
            } else if (leafA != leafB) {
                var leaf = leafA ? link.a : link.b;
                var other = leafA ? link.b : link.a;
                var oriented = new Link(leaf, other, link.distance, link.edge);
                var best = nearest.get(leaf);
                if (best == null || oriented.distance < best.distance
                        || (oriented.distance == best.distance && oriented.b.compareTo(best.b) < 0)) {
                    nearest.put(leaf, oriented);
                }
                infrastructureLinked.add(leaf);
            }
        }
        for (var attach : nearest.values()) {
            t.attachment.put(attach.a, attach.b);
            t.join(attach.a, attach.b, attach.edge);
            wired.union(index.get(attach.a), index.get(attach.b));
            whole.union(index.get(attach.a), index.get(attach.b));
        }
        for (var link : links) {
            if (isLeaf(ports, link.a) && isLeaf(ports, link.b) && !infrastructureLinked.contains(link.a)
                    && !infrastructureLinked.contains(link.b)) {
                t.join(link.a, link.b, link.edge);
                wired.union(index.get(link.a), index.get(link.b));
                whole.union(index.get(link.a), index.get(link.b));
            }
        }
        for (var link : radio) {
            t.connect(link.a, link.b);
            t.join(link.a, link.b, link.edge);
        }
        for (var link : backbone) {
            t.connect(link.a, link.b);
            t.join(link.a, link.b, link.edge);
        }
        for (var link : radio) whole.union(index.get(link.a), index.get(link.b));
        for (var link : backbone) whole.union(index.get(link.a), index.get(link.b));

        t.joinHomes(devices, list, index, wired, whole);

        var byRoot = new HashMap<Integer, Segment>();
        for (int i = 0; i < list.size(); i++) {
            var segment = byRoot.computeIfAbsent(whole.find(i), root -> {
                var created = new Segment(t.nextSegment++);
                t.all.add(created);
                return created;
            });
            segment.members.add(list.get(i));
            t.segments.put(list.get(i), segment);
            // An island is named by its first port, which is the same however much is built at once.
            t.islands.put(list.get(i), list.get(wired.find(i)));
        }
        for (var kind : Arrays.asList(radio, backbone)) {
            long latency = kind == radio ? RADIO_US : BACKBONE_US;
            for (var link : kind) {
                t.linked.put(link.a, true);
                t.linked.put(link.b, true);
                t.wireless.computeIfAbsent(link.a.pos(), k -> new HashSet<>()).add(link.b.pos());
                t.wireless.computeIfAbsent(link.b.pos(), k -> new HashSet<>()).add(link.a.pos());
                var segment = t.segments.get(link.a);
                var a = t.islands.get(link.a);
                var b = t.islands.get(link.b);
                if (a.equals(b)) continue;
                segment.islandEdges.computeIfAbsent(a, k -> new HashMap<>()).merge(b, latency, Math::min);
                segment.islandEdges.computeIfAbsent(b, k -> new HashMap<>()).merge(a, latency, Math::min);
            }
        }
    }

    /**
     * The faces of a home router other than its provider face are one network. Which face that is is settled for
     * every home router before any of them is joined, so that the answer does not depend on their order. By itself
     * a home router takes the face whose network has a router with the access role. No face which reaches one is
     * ever part of the home network, so that a house cannot be joined to the street by a second cable.
     */
    private void joinHomes(List<NodeSpec> devices, List<PortRef> list, Map<PortRef, Integer> index, Union wired,
            Union whole) {
        var providers = new HashSet<Integer>();
        for (var spec : devices) {
            if (spec.kind() != NodeKind.ROUTER || !spec.attribute("role").equals("access")) continue;
            for (var face : Face.ALL) {
                var at = index.get(portOf(spec, face));
                if (at != null && linked(list.get(at))) providers.add(whole.find(at));
            }
        }
        var homes = new ArrayList<NodeSpec>();
        var chosen = new ArrayList<Integer>();
        var outside = new ArrayList<Integer>();
        for (var spec : devices) {
            if (!isHome(spec) || !index.containsKey(new PortRef(spec.pos(), 0))) continue;
            int remembered = rememberedStreet(spec);
            int street = 0;
            for (var face : Face.ALL) {
                var at = index.get(portOf(spec, face));
                if (at != null && linked(list.get(at))
                        && (providers.contains(whole.find(at)) || face.ordinal() == remembered)) {
                    street |= 1 << face.ordinal();
                }
            }
            var text = spec.attribute("wan");
            int wan = -1;
            if (text.length() == 1 && text.charAt(0) >= '0' && text.charAt(0) <= '5') {
                wan = text.charAt(0) - '0';
            } else if (street != 0) {
                // A face which reaches a provider now, before the one which did once; then the one which did.
                for (var face : Face.ALL) {
                    var at = index.get(portOf(spec, face));
                    if (at != null && (street & 1 << face.ordinal()) != 0 && providers.contains(whole.find(at))
                            && (wan < 0 || face.ordinal() == remembered)) {
                        wan = face.ordinal();
                    }
                }
                if (wan < 0) wan = remembered;
            }
            homes.add(spec);
            chosen.add(wan);
            outside.add(wan < 0 ? street : street & ~(1 << wan));
            wans.put(spec.pos(), wan);
            if (outside.getLast() != 0) streets.put(spec.pos(), outside.getLast());
        }
        for (int i = 0; i < homes.size(); i++) {
            PortRef first = null;
            for (var face : Face.ALL) {
                var port = portOf(homes.get(i), face);
                if (face.ordinal() == chosen.get(i) || (outside.get(i) & 1 << face.ordinal()) != 0
                        || !index.containsKey(port)) {
                    continue;
                }
                if (first == null) {
                    first = port;
                    continue;
                }
                connect(first, port);
                join(first, port, INSIDE);
                wired.union(index.get(first), index.get(port));
                whole.union(index.get(first), index.get(port));
            }
        }
    }

    /**
     * The ports within {@code run} cables of a port's taps, with their distances. They come in port order, so that
     * a part built alone links things as the whole graph would. {@code distance} is all zero before and after.
     */
    private static List<Map.Entry<PortRef, Integer>> reach(Map.Entry<PortRef, List<Integer>> from, int run,
            int[][] next, Map<Integer, List<PortRef>> beside, int[] distance, int[] queue) {
        int head = 0, size = 0;
        for (int wire : from.getValue()) {
            if (distance[wire] != 0) continue;
            distance[wire] = 1;
            queue[size++] = wire;
        }
        var found = new HashMap<PortRef, Integer>();
        while (head < size) {
            int cable = queue[head++];
            int d = distance[cable];
            for (var peer : beside.getOrDefault(cable, List.of())) {
                if (from.getKey().compareTo(peer) != 0) found.putIfAbsent(peer, d);
            }
            if (d >= run) continue;
            for (int other : next[cable]) {
                if (distance[other] == 0) {
                    distance[other] = d + 1;
                    queue[size++] = other;
                }
            }
        }
        for (int i = 0; i < size; i++) distance[queue[i]] = 0;
        var hits = new ArrayList<>(found.entrySet());
        hits.sort(Map.Entry.comparingByKey());
        return hits;
    }

    private static boolean isLeaf(Map<PortRef, NodeSpec> ports, PortRef port) {
        var spec = ports.get(port);
        return spec != null && spec.kind().isLeaf();
    }
}
