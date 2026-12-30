package dev.trunkline.core.engine;

import dev.trunkline.core.addr.Cidr;
import dev.trunkline.core.addr.DeviceId;
import dev.trunkline.core.line.LineSession;
import dev.trunkline.core.border.BorderTable;
import dev.trunkline.core.line.Lines;
import dev.trunkline.core.router.RouterRole;
import dev.trunkline.core.security.ComputerRights;
import dev.trunkline.core.addr.Ip4;
import dev.trunkline.core.dhcp.LeasePool;
import dev.trunkline.core.graph.Face;
import dev.trunkline.core.graph.NetGraph;
import dev.trunkline.core.graph.NodeKind;
import dev.trunkline.core.graph.NodePos;
import dev.trunkline.core.graph.NodeSpec;
import dev.trunkline.core.graph.PortRef;
import dev.trunkline.core.graph.Topology;
import dev.trunkline.core.graph.Wires;
import dev.trunkline.core.host.HostEnv;
import dev.trunkline.core.host.HostStack;
import dev.trunkline.core.host.NetIf;
import dev.trunkline.core.host.WirelessNetwork;
import dev.trunkline.core.persist.Migrations;
import dev.trunkline.core.persist.Tree;
import dev.trunkline.core.phone.Phones;
import dev.trunkline.core.registry.RegistryService;
import dev.trunkline.core.registry.RootRegistry;
import dev.trunkline.core.router.AddressAllocator;
import dev.trunkline.core.router.PortConfig;
import dev.trunkline.core.router.RouteEntry;
import dev.trunkline.core.router.Router;
import dev.trunkline.core.router.RouterState;
import dev.trunkline.core.router.OpLog;
import dev.trunkline.core.service.CustomerBook;
import dev.trunkline.core.router.Preferences;
import dev.trunkline.core.router.Suggestions;
import dev.trunkline.core.router.Transit;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.TreeSet;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.Objects;
import java.util.PriorityQueue;
import java.util.Random;
import java.util.TreeMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * The network of one server. All state is guarded by one lock; computer threads make short calls and the
 * server thread calls {@link #tick} once per tick. Events are dispatched after the lock is released.
 * Time is counted in ticks of 50 ms; randomness comes from the seed.
 */
public final class NetEngine {
    static final long TICK_US = 50_000;
    static final long ROUTER_US = 1_000;
    /** Steps from one save format to the next; none yet. */
    static final Migrations MIGRATIONS = new Migrations(List.of());
    static final long HASH_BURST = 200_000;
    /** Ticks after a load in which interfaces that had an address before ask again at different moments. */
    static final long LOAD_WINDOW = 1200;
    static final int LOAD_SPREAD = 41;
    /** The clock is looked at after this many hops, and after this many hosts. */
    static final int HOPS_PER_CLOCK = 64;
    static final int HOSTS_PER_CLOCK = 16;
    static final int BUSY_WINDOW = 1200;
    static final int BUSIEST = 5;
    /** Rate limit tables of computers are swept when they grow past this. */
    static final int LIMITER_ENTRIES = 1024;
    /** A wireless base covering more cells than this is kept in a list which is always searched. */
    static final int MAX_CELLS = 64;
    /** A sender with fewer packets than this in flight is still accepted when the network is full. */
    static final int RESERVED_PER_HOST = 16;
    /** Explicit DHCP requests of a program are sent at most this often for each interface. */
    static final long DHCP_INTERVAL_TICKS = 20;
    static final int MAX_FLOWS = 2048;
    static final long FLOW_TICKS = 2400;
    /** Added to a link nobody pays for or lets in, so that a paid path beats it at any preference cost and length. */
    static final long UNPAID = 1L << 40;
    final Introductions introductions = new Introductions();

    /** A receiver: a router port, or a computer (with the interface the packet arrives on, null if local). */
    record Receiver(HostStack host, NetIf iface, PortRef router) {
        static Receiver of(PortRef port) {
            return new Receiver(null, null, port);
        }

        PortRef port() {
            return router != null ? router : iface == null ? null : iface.port();
        }
    }

    record Hop(Packet packet, PortRef from, Receiver to, long readyUs, long order) {
    }

    /** A program or service event, or (with {@code task} set) a Java notification. */
    record Event(HostStack host, String name, Object[] args, Runnable task) {
        Event(HostStack host, String name, Object[] args) {
            this(host, name, args, null);
        }
    }

    static final class PortQueue {
        long busyUntilUs;
        final ArrayDeque<Long> departures = new ArrayDeque<>();
    }

    record Choice(NetIf iface, Receiver target, DropReason drop) {
    }

    /** Persistent settings of an interface, by device id; {@code used} is when they were last in use. */
    record SavedIf(boolean staticMode, Cidr address, Ip4 gateway, List<Ip4> dns, String ssid, String key,
            long claim, Ip4 lastAddress, long used) {
        /** Everything but when it was last used. */
        boolean sameSettings(SavedIf other) {
            return staticMode == other.staticMode && Objects.equals(address, other.address)
                    && Objects.equals(gateway, other.gateway) && Objects.equals(dns, other.dns)
                    && Objects.equals(ssid, other.ssid) && Objects.equals(key, other.key) && claim == other.claim
                    && Objects.equals(lastAddress, other.lastAddress);
        }
    }

    record SavedNode(NodeSpec spec, DeviceId id, Tree tree) {
    }

    record Lock(byte[] salt, byte[] hash) {
    }

    record Provision(String role, String config) {
    }

    /** An access point or tower and how far it reaches. */
    record Station(NodeSpec spec, double range) {
    }

    /** A linked interface and its computer, as the address index knows it. */
    record Member(HostStack host, NetIf iface) {
    }

    /** A host to be looked at in a tick. */
    record Alarm(long tick, HostStack host) {
    }

    final NetLimits limits;
    final EventSink sink;
    final Random random;
    final ReentrantLock lock = new ReentrantLock();
    final ThreadLocal<Boolean> dispatching = ThreadLocal.withInitial(() -> false);
    final List<Event> outbox = new ArrayList<>();
    final AtomicInteger secureStreams = new AtomicInteger();
    final Faults faults;
    final HostEnv env = new HostBridge(this);

    final NetGraph graph = new NetGraph();
    final Map<NodePos, DeviceId> devices = new TreeMap<>();
    final Map<NodePos, RouterState> routers = new TreeMap<>();
    final AddressAllocator allocator = new AddressAllocator();
    final RootRegistry registry = new RootRegistry();
    final Map<Integer, HostStack> hosts = new LinkedHashMap<>();
    final Map<NodePos, HostStack> builtins = new TreeMap<>();
    final Map<NodePos, NetIf> wired = new TreeMap<>();
    final AddressedMap<DeviceId, SavedIf> saved = new AddressedMap<>(SavedIf::lastAddress,
            s -> s.address == null ? null : s.address.address());
    final Map<NodePos, SavedNode> savedNodes = new HashMap<>();
    final Map<NodePos, Lock> locks = new TreeMap<>();
    final Map<Integer, List<NodePos>> unlocked = new HashMap<>();
    final Map<Integer, ArrayDeque<Long>> passwordAttempts = new HashMap<>();
    final Map<Integer, Provision> provisions = new TreeMap<>();
    final Map<Integer, long[]> hashBudgets = new HashMap<>();
    final Map<Integer, ArrayDeque<Long>> keyAttempts = new HashMap<>();
    final Map<DeviceId, Provision> deviceProvisions = new TreeMap<>();
    final Map<NodePos, RouterState.Counters> traffic = new HashMap<>();
    final PhoneService phones = new PhoneService(this);
    final FaxService faxes = new FaxService(this, new PhoneFaxLine(phones));
    final LockerService lockers = new LockerService(this);
    final RelayService relays = new RelayService(this);
    final Approvals approvals = new Approvals(this);
    final Taps taps = new Taps(this);
    final Cables cables = new Cables(this);

    /** Access points and towers by dimension and 256-block cell, and those too wide-reaching for cells. */
    final Map<String, Map<Long, List<Station>>> cells = new HashMap<>();
    final List<Station> wide = new ArrayList<>();
    boolean basesDirty = true;
    final Set<DeviceId> deviceIds = new HashSet<>();
    /** Changed positions which are not in the topology yet. */
    final TreeSet<NodePos> pending = new TreeSet<>();
    /** Something other than a new cable is pending, so that it cannot wait. */
    boolean urgent;
    long firstPending;
    long quietAt;
    BackboneBudget.Mode builtMode;
    long partialBuilds;
    long topologySerial;
    final Map<Integer, List<Member>> members = new HashMap<>();
    final Map<DeviceId, List<Member>> byDevice = new HashMap<>();
    final Map<NodePos, List<Client>> clientsAt = new HashMap<>();
    final PriorityQueue<Alarm> alarms = new PriorityQueue<>((a, b) -> a.tick != b.tick
            ? Long.compare(a.tick, b.tick) : Long.compare(a.host.order, b.host.order));
    final Map<Integer, Long> alarmAt = new HashMap<>();
    /** Hosts which run a Java service and are told of every tick. */
    final Set<HostStack> listening = new LinkedHashSet<>();
    long hostOrder;
    final Map<NetIf, Long> notBefore = new HashMap<>();
    long loadedAt = Long.MIN_VALUE / 2;
    long savedLimit;
    boolean routesStale;
    volatile String homeFallback = "";
    /** Hosts left over when a tick's time ran out, served before all others in the next. */
    final LinkedHashSet<HostStack> deferred = new LinkedHashSet<>();
    final List<Consumer<DeviceNotice>> deviceObservers = new ArrayList<>();
    final Map<LinkStats.Key, Boolean> linkStates = new LinkedHashMap<>();
    final Map<PortRef, LinkStats.Key> portKeys = new HashMap<>();
    Map<Integer, Integer> hopsBy = new HashMap<>();
    Map<Integer, Integer> hopsBefore = new HashMap<>();
    LongSupplier nanos = System::nanoTime;
    Topology topology;
    /** Routers whose revision already moved in the current outermost locked section. */
    final java.util.Set<RouterState> revised = new java.util.HashSet<>();
    final Map<Integer, Map<Ip4, Receiver>> index = new HashMap<>();
    final Map<Integer, Receiver> anycast = new HashMap<>();
    final Map<NodePos, List<RouteEntry>> automatic = new HashMap<>();

    /** Hops which are not due yet, in time order. */
    final PriorityQueue<Hop> queue = new PriorityQueue<>((a, b) ->
            a.readyUs != b.readyUs ? Long.compare(a.readyUs, b.readyUs) : Long.compare(a.order, b.order));
    /** Due hops by sending host, served in turn so that no sender can take the whole budget. */
    final LinkedHashMap<Integer, ArrayDeque<Hop>> ready = new LinkedHashMap<>();
    final Map<Integer, Integer> inFlightBy = new HashMap<>();
    int inFlight;
    final Map<NodePos, List<RouteEntry>> localCache = new HashMap<>();
    List<Object> routeInputs;
    long refreshes;
    long interfaceLooks;
    long routeComputations;
    long topologyBuilds;
    final RefreshCounters counters = new RefreshCounters();
    final Map<Object, PortQueue> portQueues = new HashMap<>();
    final Map<DropReason, Long> drops = new EnumMap<>(DropReason.class);
    long order;
    long hops;
    long delivered;
    long forwarded;
    long now;
    long lastTickNumber = Long.MIN_VALUE;
    long claims;
    /** The time of day in UTC epoch milliseconds, for when service ends. */
    java.util.function.LongSupplier wallClock = System::currentTimeMillis;
    int nextBuiltin = -1;
    int icmpBudget;

    // The carrier's classes (internet contract section 7). The engine calls them and saves their trees.
    final OpLog opLog = new OpLog();
    final Transit transit = new Transit();
    /** The records of the routers: every question about service is asked here. */
    final CustomerBook book = new CustomerBook();
    final Suggestions suggestions = new Suggestions();
    final Map<DeviceId, Preferences> preferences = new HashMap<>();
    final LinkStats linkStats = new LinkStats(this::wallClock);
    final BaseAccess baseAccess = new BaseAccess(pos -> {
        var spec = node(pos);
        return spec == null ? "" : spec.attributes().getOrDefault("carrier", "");
    });
    final BackboneBudget backbone = new BackboneBudget();

    final LineTable lines = new LineTable(this);
    final ComputerRights rights = new ComputerRights();
    final BorderForwarding borderNetwork = new BorderForwarding(this);
    final BorderTable borders = new BorderTable(borderNetwork);
    final Capacity capacity = new Capacity(this);
    final PathWalk pathWalk = new PathWalk(this);
    final Homes homes = new Homes(this);
    final Derived derived = new Derived(this);
    final Addressing addressing = new Addressing(this);
    final Routing routing = new Routing(this);
    final Forwarding forwarding = new Forwarding(this);
    final Dhcp dhcp = new Dhcp(this);
    final Wireless wireless = new Wireless(this);
    final Inspect inspect = new Inspect(this);
    final DeviceAccess access = new DeviceAccess(this);
    final Persistence persistence = new Persistence(this);
    final DeviceTransfer transfer = new DeviceTransfer(this);
    final Providers providers = new Providers(this);
    /** The second password of a managed router, which gives the home side only. */
    final Map<NodePos, Lock> homeLocks = new TreeMap<>();
    final Map<Integer, List<NodePos>> homeUnlocked = new HashMap<>();
    final HomeNat homeNat = new HomeNat(this);
    /** Notices since the last tick; each is told once. */
    private final LinkedHashSet<LineNotice> notices = new LinkedHashSet<>();
    private long borderGeneration;
    /** Which peer of a border router a neighbour on a port is, until routes or the network change. */
    private final Map<String, String> peerNames = new HashMap<>();
    private String peerNamesFor = "";
    final List<Consumer<LineNotice>> lineObservers = new ArrayList<>();

    public NetEngine(NetLimits limits, long seed, EventSink sink) {
        this.limits = limits;
        this.sink = sink;
        this.random = new Random(seed);
        this.faults = new Faults(seed);
        this.icmpBudget = limits.icmpErrorsPerTick;
        transit.attach(linkStats, this::wallClock);
        baseAccess.attach(linkStats, this::wallClock);
        registry.providers().claimed = () -> allocator.claims().stream().map(AddressAllocator.Claim::prefix).toList();
        borders.changed = (border, peer) -> notice(border, "route", peer, "");
    }

    // ---- locking and events ----

    /** Runs {@code action} under the engine lock, then dispatches any events it raised. */
    public <T> T locked(Supplier<T> action) {
        lock.lock();
        if (lock.getHoldCount() == 1) revised.clear();
        try {
            return action.get();
        } finally {
            boolean outermost = lock.getHoldCount() == 1;
            lock.unlock();
            if (outermost) dispatch();
        }
    }

    void run(Runnable action) {
        locked(() -> {
            action.run();
            return null;
        });
    }

    void dispatch() {
        if (dispatching.get()) return; // the outer loop picks up anything raised by a listener
        dispatching.set(true);
        try {
            while (true) {
                List<Event> batch;
                lock.lock();
                try {
                    batch = new ArrayList<>(outbox);
                    outbox.clear();
                } finally {
                    lock.unlock();
                }
                if (batch.isEmpty()) return;
                for (var event : batch) {
                    try {
                        if (event.task != null) {
                            event.task.run();
                            continue;
                        }
                        var listener = event.host.listener();
                        if (listener != null) listener.event(event.name, event.args);
                        else sink.event(event.host.id, event.name, event.args);
                    } catch (RuntimeException e) {
                        System.getLogger("trunkline").log(System.Logger.Level.ERROR, "Event handler failed", e);
                    }
                }
            }
        } finally {
            dispatching.set(false);
        }
    }

    public NetLimits limits() {
        return limits;
    }

    /** Replaces the clock of the per-tick time budget; for tests. */
    public void setNanoClock(LongSupplier clock) {
        run(() -> nanos = clock);
    }

    /** Replaces the time of day used for service; for tests. */
    public void setWallClock(java.util.function.LongSupplier clock) {
        run(() -> wallClock = clock);
    }

    /** The time of day service is measured against, in UTC epoch milliseconds. */
    public long wallClock() {
        return locked(() -> wallClock.getAsLong());
    }

    public Faults faults() {
        return faults;
    }

    public RootRegistry registry() {
        return registry;
    }

    /** The telephones: phone blocks and computers' own phones. */
    public Phones phones() {
        return phones;
    }

    /** Fax sending and receiving on top of the telephones. */
    public dev.trunkline.core.fax.Faxes faxes() {
        return faxes;
    }

    /** The lockers which answer on the network. */
    public dev.trunkline.core.locker.Lockers lockers() {
        return lockers;
    }

    /** The network relays which answer on the network. */
    public dev.trunkline.core.relay.Relays relays() {
        return relays;
    }

    // ---- device approval ----

    /** A device which a router or switch with approval on has not let in. {@code since} is in engine ticks. */
    public record Waiting(DeviceId id, NodePos pos, NodeKind kind, long since) {
    }

    /** {@code device} started waiting at the router or switch {@code at}, which stands at {@code pos}. */
    public record WaitingNotice(DeviceId at, NodePos pos, DeviceId device) {
    }

    /** Whether new devices wait for approval at the router or switch here. */
    public boolean approval(NodePos at) {
        return locked(() -> approvals.on(at));
    }

    /** Switches the setting; on approves everything connected now. Throws "invalid" for another kind of block. */
    public void setApproval(NodePos at, boolean on) {
        run(() -> approvals.set(at, on));
    }

    /** The devices waiting at {@code at}, oldest first; empty when the setting is off. */
    public List<Waiting> waiting(NodePos at) {
        return locked(() -> {
            derived.refresh();
            return approvals.waiting(at);
        });
    }

    public Set<DeviceId> approved(NodePos at) {
        return locked(() -> approvals.approved(at));
    }

    /** Throws "invalid" when the setting is off there and "limit" at 256 approved devices. */
    public void approve(NodePos at, DeviceId id) {
        run(() -> approvals.approve(at, id));
    }

    /** Removes approval, or dismisses a waiting device until it is disconnected. */
    public void refuse(NodePos at, DeviceId id) {
        run(() -> approvals.refuse(at, id));
    }

    /** Told under the engine lock: the observer may only queue something. Closing the result stops it. */
    public AutoCloseable observeWaiting(Consumer<WaitingNotice> observer) {
        return locked(() -> {
            approvals.observers.add(observer);
            return () -> run(() -> approvals.observers.remove(observer));
        });
    }

    // ---- cable taps ----

    /**
     * Copies what passes the stretch of cable of the tap block at {@code pos} to {@code listener}, until closed. A
     * second call for the same block replaces the first. The listener is called outside the engine lock, on the
     * thread which released it. Throws "invalid" if there is no tap there.
     */
    public dev.trunkline.core.tap.Tap tap(NodePos pos, dev.trunkline.core.tap.TapListener listener) {
        return locked(() -> taps.open(pos, listener));
    }

    /** The internal clock in ticks. Monotonic across save and load. */
    public long now() {
        return locked(() -> now);
    }

    public Metrics metrics() {
        return locked(() -> new Metrics(now, hops, delivered, forwarded, Map.copyOf(drops), inFlight));
    }

    /** Interfaces looked at to list what is attached to a router, for tests of what that costs. */
    public long interfaceLooks() {
        return locked(() -> interfaceLooks);
    }

    /**
     * How often derived state was rebuilt since the start, and what that cost; for diagnostics and tests. Times are
     * in nanoseconds. {@code mostInTick} and {@code mostNanosInTick} are the most refreshes and the most time in them
     * from one tick to the next,
     * {@code phaseNanos} is where the time of the refreshes went, {@code callers} counts them by who asked and
     * {@code reasons} counts the changes which made derived state stale.
     */
    public record Work(long topologyBuilds, long refreshes, long routeComputations, long partialBuilds,
            long refreshNanos, long refreshMaxNanos, long mostInTick, long mostNanosInTick, Map<String, Long> phaseNanos,
            Map<String, Long> callers, Map<String, Long> reasons) {
    }

    public Work work() {
        return locked(() -> new Work(topologyBuilds, refreshes, routeComputations, partialBuilds, counters.nanos,
                counters.maxNanos, counters.mostInTick, counters.mostNanosInTick, counters.phases(), counters.callers(), counters.reasons()));
    }

    /** Derives everything again now and returns the nanoseconds it took; for the load measurement. */
    public long timedRefresh() {
        return locked(() -> {
            derived.invalidate(Derived.Reason.MEASUREMENT);
            long start = System.nanoTime();
            derived.refresh();
            return System.nanoTime() - start;
        });
    }

    public List<Stats.Gauge> gauges() {
        return inspect.gauges();
    }

    public String ownerOfHost(int hostId) {
        return inspect.ownerOfHost(hostId);
    }

    /** The computer of a wireless interface has passed to {@code owner}; nothing else about it changes. */
    public void setWirelessOwner(int hostId, String ifName, String owner) {
        locked(() -> {
            var host = hosts.get(hostId);
            var iface = host == null ? null : host.interfaces.get(ifName);
            if (iface != null && iface.wireless) iface.owner = owner;
            return null;
        });
    }

    /** A computer on radio alone whose player nobody knows: it counts as nobody, not as some other nobody. */
    public boolean ownerUnknownOnRadio(int hostId) {
        return inspect.ownerUnknownOnRadio(hostId);
    }

    // ---- for PhoneService (same package; lock held) ----

    void later(Runnable task) {
        outbox.add(new Event(null, null, null, task));
    }

    HostEnv env() {
        return env;
    }

    HostStack existingHost(int hostId) {
        return hosts.get(hostId);
    }

    NodePos blockOf(int hostId) {
        for (var entry : builtins.entrySet()) {
            if (entry.getValue().id == hostId) return entry.getKey();
        }
        return null;
    }

    /** Whether two hosts share a network, or are on two networks of one router. */
    boolean nearby(HostStack a, HostStack b) {
        derived.refresh();
        for (var mine : a.interfaces.values()) {
            for (var theirs : b.interfaces.values()) {
                if (!mine.up || !theirs.up) continue;
                var one = topology.segmentOf(mine.port());
                var two = topology.segmentOf(theirs.port());
                if (one == two) return true;
                for (var port : one.members) {
                    // The faces of a home router are not ports of one network: its provider side is outside.
                    if (port.face() < 0 || homes.get(port.pos()) != null || !active(port)) continue;
                    for (var other : two.members) {
                        if (other.pos().equals(port.pos()) && other.face() >= 0 && active(other)) return true;
                    }
                }
            }
        }
        return false;
    }

    // ---- topology ----

    public DeviceId newDeviceId() {
        return locked(() -> {
            while (true) {
                // Locally administered, unicast.
                var id = new DeviceId(0x0200_0000_0000L | random.nextLong() & 0x00FF_FFFF_FFFFL);
                if (!deviceIds.contains(id) && !saved.containsKey(id)) return id;
            }
        });
    }

    /** Adds or updates a block. Cables, devices and attributes may all be changed this way. */
    public void put(NodeSpec spec) {
        run(() -> {
            var old = graph.get(spec.pos());
            if (spec.kind() != NodeKind.CABLE) cables.set(spec.pos(), "");
            if (!graph.put(spec)) return;
            boolean newCable = old == null && spec.kind() == NodeKind.CABLE;
            if (!(newCable && settled() && deadEnd(spec))) changed(spec.pos(), newCable);
            if (radio(old) || radio(spec)) basesDirty = true;
            if (old != null && old.kind() != spec.kind()) forgetNode(spec.pos(), old);
            else if (old != null && radio(old) && old.kind() != NodeKind.TOWER_MAST && handedOver(old, spec)) {
                forgetBase(spec.pos());
            }
            if (spec.kind() != NodeKind.CABLE && spec.kind() != NodeKind.TOWER_MAST) {
                devices.computeIfAbsent(spec.pos(), p -> {
                    var id = newDeviceId();
                    deviceIds.add(id);
                    return id;
                });
            }
            if (spec.kind() == NodeKind.ROUTER) {
                var state = routers.computeIfAbsent(spec.pos(), p -> new RouterState());
                if (old != null && old.kind() == NodeKind.ROUTER && !old.attribute("owner").equals(spec.attribute("owner"))) {
                    reclaim(spec.pos(), state);
                    // What one owner agreed to does not pass to the next.
                    if (!old.attribute("owner").isEmpty()) transit.forget(devices.get(spec.pos()));
                }
            }
            if (spec.kind() == NodeKind.REGISTRY) registryHost(spec.pos());
        });
    }

    static boolean radio(NodeSpec spec) {
        return spec != null && (spec.kind() == NodeKind.ACCESS_POINT || spec.kind() == NodeKind.TOWER
                || spec.kind() == NodeKind.TOWER_MAST);
    }

    static boolean handedOver(NodeSpec old, NodeSpec spec) {
        return !old.attribute("owner").isEmpty() && !old.attribute("owner").equals(spec.attribute("owner"));
    }

    boolean settled() {
        return topology != null && pending.isEmpty();
    }

    /**
     * Whether a cable, just added or just removed, ends nowhere: it touches no device and at most one other cable,
     * so it links nothing. A run which thereby crosses the length up to which all on it simply reach each other is
     * not one, because that changes how distances are judged.
     */
    boolean deadEnd(NodeSpec cable) {
        // A patch cable also links round corners, so what it or a neighbour of one ends in is not seen here.
        if (Wires.isWire(cable)) return false;
        NodePos one = null;
        for (var face : Face.values()) {
            if (!cable.open(face)) continue;
            var other = graph.get(cable.pos().offset(face));
            if (other == null || !other.open(face.opposite()) || other.kind() == NodeKind.TOWER_MAST) continue;
            if (other.kind() != NodeKind.CABLE || Wires.isWire(other)) return false;
            if (!cable.joins(other)) continue;
            if (one != null) return false;
            one = other.pos();
        }
        if (one == null) return true;
        int run = limits.topology().run(cable.medium());
        // The size of the run without this cable, counted no further than needed.
        var seen = new HashSet<NodePos>();
        var queue = new ArrayList<NodePos>();
        seen.add(one);
        queue.add(one);
        for (int i = 0; i < queue.size() && seen.size() <= run; i++) {
            var at = graph.get(queue.get(i));
            for (var face : Face.values()) {
                if (!at.open(face)) continue;
                var pos = at.pos().offset(face);
                var other = graph.get(pos);
                if (Wires.isWire(other)) return false;
                if (other != null && other.kind() == NodeKind.CABLE && at.joins(other)
                        && other.open(face.opposite()) && !pos.equals(cable.pos()) && seen.add(pos)) {
                    queue.add(pos);
                }
            }
        }
        return seen.size() != run;
    }

    /** New cables wait a little for the rest of a build; everything else is worked out at the next use. */
    void changed(NodePos pos, boolean newCable) {
        if (pending.isEmpty()) firstPending = now;
        pending.add(pos);
        if (newCable) quietAt = now + limits.topologyDebounceTicks;
        else urgent = true;
    }

    /** Works out any waiting cable changes now, rather than when they are due. */
    public void settle() {
        run(() -> {
            if (!pending.isEmpty()) urgent = true;
            derived.refresh();
        });
    }

    /** A router changed hands: its prefixes are claimed again in the new owner's name. */
    void reclaim(NodePos pos, RouterState state) {
        for (int port = 0; port < RouterState.PORTS; port++) {
            allocator.release(holder(pos, port));
            var address = state.ports[port].address();
            if (address != null) allocator.claim(address, owner(pos), holder(pos, port));
        }
        derived.invalidate(Derived.Reason.DEVICE);
    }

    /** Only for real block removal, never for chunk unloading. */
    public void remove(NodePos pos) {
        run(() -> {
            cables.set(pos, "");
            var removed = graph.remove(pos);
            if (removed == null) return;
            if (radio(removed)) basesDirty = true;
            if (removed.kind() == NodeKind.CABLE && settled() && deadEnd(removed)) return;
            changed(pos, false);
            forgetNode(pos, removed);
        });
    }

    /** Records, routes and rights kept by device id. */
    void forgetService(DeviceId id) {
        book.forget(id);
        borders.forget(id);
        rights.clear(id);
    }

    void forgetBase(NodePos pos) {
        baseAccess.forget(pos);
        opLog.forget(pos.toString());
    }

    void forgetNode(NodePos pos, NodeSpec old) {
        var served = builtins.get(pos);
        if (served != null) {
            faxes.remove(served.id);
            phones.remove(served.id); // before the block is forgotten, so observers learn which
            lockers.remove(served.id);
            relays.remove(served.id);
        }
        var builtin = builtins.remove(pos);
        if (builtin != null) {
            hosts.remove(builtin.id);
            listening.remove(builtin);
            alarmAt.remove(builtin.id);
        }
        var iface = wired.remove(pos);
        if (iface != null) {
            var host = hosts.get(iface.hostId);
            if (host != null) host.interfaces.remove(iface.name);
            notBefore.remove(iface);
            portQueues.remove(iface);
        }
        var id = devices.remove(pos);
        if (id != null) {
            deviceIds.remove(id);
            saved.remove(id);
            deviceProvisions.remove(id);
            forgetService(id);
        }
        traffic.remove(pos);
        approvals.forget(pos);
        taps.forget(pos);
        if (radio(old) && old.kind() != NodeKind.TOWER_MAST) forgetBase(pos);
        if (routers.remove(pos) != null) {
            for (int port = 0; port < RouterState.PORTS; port++) {
                allocator.release(holder(pos, port));
                portQueues.remove(new PortRef(pos, port));
                portKeys.remove(new PortRef(pos, port));
            }
            if (id != null) {
                transit.forget(id);
                suggestions.forget(id);
                preferences.remove(id);
                opLog.forget(id.toString());
            }
        }
        locks.remove(pos);
        unlocked.values().forEach(list -> list.remove(pos));
        homeLocks.remove(pos);
        homeUnlocked.values().forEach(list -> list.remove(pos));
        derived.invalidate(Derived.Reason.TOPOLOGY);
    }

    public NodeSpec node(NodePos pos) {
        return locked(() -> graph.get(pos));
    }

    public List<NodeSpec> nodesInChunk(String dim, int cx, int cz) {
        return locked(() -> graph.nodesInChunk(dim, cx, cz));
    }

    /** Every block of one kind, loaded or not. */
    public List<NodeSpec> nodesOfKind(NodeKind kind) {
        return locked(() -> {
            var out = new ArrayList<NodeSpec>();
            if (kind == NodeKind.CABLE) {
                for (var spec : graph.nodes()) if (spec.kind() == kind) out.add(spec);
            } else {
                for (var pos : graph.ofKind(kind)) out.add(graph.get(pos));
            }
            return out;
        });
    }

    /** Where the wireless interface of this device is, or null. */
    public NodePos wirelessPosition(DeviceId device) {
        return locked(() -> {
            derived.refresh();
            for (var member : byDevice.getOrDefault(device, List.of())) {
                if (member.iface.wireless) return member.iface.pos;
            }
            return null;
        });
    }

    /** Whether a router is on the network of this block, by cable or radio. */
    public boolean reachesRouter(NodePos pos) {
        return locked(() -> {
            derived.refresh();
            var segment = graph.get(pos) == null ? null : topology.segmentOf(PortRef.device(pos));
            if (segment == null) return false;
            return segment.members.stream().anyMatch(port -> port.face() >= 0 && routers.containsKey(port.pos()));
        });
    }

    public long graphVersion() {
        return locked(graph::version);
    }

    /** The segments as they are now. A change of the graph makes a new one, so what is returned stays as it was. */
    public Topology topology() {
        return locked(() -> {
            derived.refresh();
            return topology;
        });
    }

    public DeviceId deviceId(NodePos pos) {
        return locked(() -> devices.get(pos));
    }

    // ---- computers and interfaces ----

    /** The stack of a computer, created on first use. */
    public HostStack host(int hostId) {
        return locked(() -> {
            if (hostId < 0) {
                var builtin = hosts.get(hostId);
                if (builtin == null) throw new NetException("not_found", "no such built-in host");
                return builtin;
            }
            return hosts.computeIfAbsent(hostId, this::adopt);
        });
    }

    HostStack adopt(int hostId) {
        var host = new HostStack(hostId, env);
        host.order = ++hostOrder;
        host.schedule(tick -> alarm(host, tick), () -> {
            if (host.listener() != null && hosts.get(host.id) == host) listening.add(host);
            else listening.remove(host);
        });
        return host;
    }

    HostStack newBuiltin(NodePos pos) {
        var host = adopt(nextBuiltin--);
        hosts.put(host.id, host);
        builtins.put(pos, host);
        return host;
    }

    void registryHost(NodePos pos) {
        if (builtins.containsKey(pos)) return;
        var host = newBuiltin(pos);
        var iface = new NetIf(host.id, "eth0", false, devices.get(pos), pos);
        iface.anycast = true;
        iface.staticMode = true;
        iface.staticAddress = iface.address = new Cidr(Ip4.REGISTRY, 32);
        iface.dhcp = NetIf.Dhcp.IDLE;
        host.interfaces.put(iface.name, iface);
        wired.put(pos, iface);
        derived.invalidate(Derived.Reason.HOST);
        RegistryService.install(this, host, registry);
    }

    /** The host of a Java service on a registry or phone node. */
    public HostStack builtinHost(NodePos pos) {
        return locked(() -> {
            var existing = builtins.get(pos);
            if (existing != null) return existing;
            var spec = graph.get(pos);
            if (spec == null || !spec.kind().isLeaf()) throw new NetException("invalid", "not a service node");
            var host = newBuiltin(pos);
            attachNic(host.id, "eth0", pos);
            return host;
        });
    }

    /** Attaches the NIC block at {@code pos} to a computer. Its settings follow the device, not the computer. */
    public void attachNic(int hostId, String ifName, NodePos pos) {
        run(() -> {
            var spec = graph.get(pos);
            if (spec == null || !spec.kind().isLeaf() || spec.kind() == NodeKind.REGISTRY
                    || (spec.kind() == NodeKind.PHONE || spec.kind() == NodeKind.LOCKER
                    || spec.kind() == NodeKind.TAP || spec.kind() == NodeKind.RELAY) && hostId >= 0) {
                throw new NetException("invalid", "no network interface there");
            }
            var host = host(hostId);
            var existing = host.interfaces.get(ifName);
            if (existing != null && !existing.wireless && existing.pos.equals(pos)) return;
            var previous = wired.get(pos);
            if (previous != null) detach(previous.hostId, previous.name);
            add(host, new NetIf(hostId, ifName, false, devices.get(pos), pos));
        });
    }

    /** A wireless interface of a computer which belongs to nobody. */
    public void attachWireless(int hostId, String ifName, DeviceId device, NodePos position) {
        attachWireless(hostId, ifName, device, position, "");
    }

    /**
     * A wireless interface (pocket computer or turtle). The id must be persistent, see {@link #newDeviceId}.
     * {@code owner} is the player who holds the pocket computer or whose turtle it is, or "" for nobody.
     */
    public void attachWireless(int hostId, String ifName, DeviceId device, NodePos position, String owner) {
        run(() -> {
            var host = host(hostId);
            var existing = host.interfaces.get(ifName);
            if (existing != null && existing.wireless && existing.device.equals(device)) {
                existing.owner = owner;
                moveWireless(hostId, ifName, position);
                return;
            }
            var iface = new NetIf(hostId, ifName, true, device, position);
            iface.owner = owner;
            add(host, iface);
        });
    }

    void add(HostStack host, NetIf iface) {
        if (!iface.name.matches("[a-z][a-z0-9]{0,15}")) throw new NetException("invalid", "invalid interface name");
        detach(host.id, iface.name);
        if (host.interfaces.size() >= limits.maxInterfaces) throw new NetException("limit", "too many interfaces");
        var settings = saved.get(iface.device);
        if (settings != null) {
            iface.ssid = settings.ssid;
            iface.key = settings.key;
            iface.staticMode = settings.staticMode;
            iface.staticAddress = settings.address;
            iface.staticGateway = settings.gateway;
            iface.staticDns = settings.dns;
            iface.claim = settings.claim;
            iface.dhcpOffer = settings.lastAddress;
            if (settings.staticMode) {
                iface.address = settings.address;
                iface.gateway = settings.gateway;
                iface.dns = settings.dns;
            }
        }
        host.interfaces.put(iface.name, iface);
        if (!iface.wireless) wired.put(iface.pos, iface);
        // After a restart everything would ask for its address in the same tick.
        if (settings != null && !settings.staticMode && settings.lastAddress != null && now < loadedAt + LOAD_WINDOW) {
            notBefore.put(iface, now + spread(iface.device, LOAD_SPREAD));
        }
        derived.invalidate(Derived.Reason.HOST);
    }

    /** A number below {@code bound} which is the same for one device every time. */
    static long spread(DeviceId device, long bound) {
        return Math.floorMod(device.value() * 0x9E3779B97F4A7C15L >>> 32, Math.max(1, bound));
    }

    public void detachNic(int hostId, String ifName) {
        run(() -> detach(hostId, ifName));
    }

    void detach(int hostId, String ifName) {
        var host = hosts.get(hostId);
        var iface = host == null ? null : host.interfaces.remove(ifName);
        if (iface == null) return;
        remember(iface);
        if (!iface.wireless) wired.remove(iface.pos, iface);
        portQueues.remove(iface);
        notBefore.remove(iface);
        host.staticRoutes.removeIf(route -> route.interfaceName().equals(ifName));
        derived.invalidate(Derived.Reason.HOST);
        if (host.running()) env.emit(host, "trunkline_link", ifName, false, "detached");
    }

    void remember(NetIf iface) {
        if (iface.anycast) return;
        saved.put(iface.device, new SavedIf(iface.staticMode, iface.staticAddress, iface.staticGateway, iface.staticDns,
                iface.ssid, iface.key, iface.claim, iface.address != null ? iface.address.address() : iface.dhcpOffer,
                now));
        if (saved.size() > Math.max(savedLimit, limits.maxSavedInterfaces)) trimSaved();
    }

    /**
     * Forgets the settings of devices which are not placed as blocks and not in use, unused longest first and
     * those with a chosen wireless network last: handheld devices pile up otherwise. An address set by hand is
     * never forgotten.
     */
    void trimSaved() {
        var attached = attachedDeviceIds();
        var old = saved.entrySet().stream()
                .filter(e -> !e.getValue().staticMode && !deviceIds.contains(e.getKey()) && !attached.contains(e.getKey()))
                .sorted((a, b) -> {
                    boolean chosenA = !a.getValue().ssid.isEmpty(), chosenB = !b.getValue().ssid.isEmpty();
                    return chosenA != chosenB ? Boolean.compare(chosenA, chosenB)
                            : Long.compare(a.getValue().used, b.getValue().used);
                }).map(Map.Entry::getKey).toList();
        for (int i = 0; i < old.size() - limits.maxSavedInterfaces; i++) saved.remove(old.get(i));
        // Not again until an eighth of the limit more has gathered.
        savedLimit = saved.size() + Math.max(1, limits.maxSavedInterfaces / 8);
    }

    /** Drops rate limit records which no longer limit anything, once there are many. */
    void sweep(Map<Integer, ArrayDeque<Long>> attempts) {
        if (attempts.size() <= LIMITER_ENTRIES) return;
        attempts.values().removeIf(q -> q.isEmpty() || now - q.peekLast() >= 1200);
    }

    Set<DeviceId> attachedDeviceIds() {
        var out = new HashSet<DeviceId>();
        for (var host : hosts.values()) {
            for (var iface : host.interfaces.values()) out.add(iface.device);
        }
        return out;
    }

    NetIf iface(HostStack host, String name) {
        var iface = host.interfaces.get(name);
        if (iface == null) throw new NetException("not_found", "no such interface");
        return iface;
    }

    public void moveWireless(int hostId, String ifName, NodePos position) {
        wireless.moveWireless(hostId, ifName, position);
    }

    public void configureWireless(int hostId, String ifName, String ssid, String key) {
        wireless.configureWireless(hostId, ifName, ssid, key);
    }

    public List<WirelessNetwork> surveyWireless(int hostId, String ifName) {
        return wireless.surveyWireless(hostId, ifName);
    }

    public boolean wirelessByCarrier(int hostId, String ifName, String ssid, String kind, String owner) {
        return wireless.wirelessByCarrier(hostId, ifName, ssid, kind, owner);
    }

    public String wirelessAccess(int hostId, String ifName, String ssid, String kind, String owner, String key) {
        return wireless.wirelessAccess(hostId, ifName, ssid, kind, owner, key);
    }

    public void pickWireless(int hostId, String ifName, String ssid, String key, String kind, String owner) {
        wireless.pickWireless(hostId, ifName, ssid, key, kind, owner);
    }

    public String joinWireless(int hostId, String ifName, String ssid, String kind, String owner, String key) {
        return wireless.joinWireless(hostId, ifName, ssid, kind, owner, key);
    }

    public boolean wirelessNeedsPlan(int hostId, String ifName, String ssid, String kind, String owner) {
        return wireless.wirelessNeedsPlan(hostId, ifName, ssid, kind, owner);
    }

    public boolean wirelessServed(int hostId, String ifName) {
        return wireless.wirelessServed(hostId, ifName);
    }

    record Base(NodeSpec spec, double distance, double range) {
    }

    /** Frames through one device since the server started (not saved). */
    public record Traffic(long rxPackets, long txPackets, long rxBytes, long txBytes, long drops) {
    }

    public Traffic deviceCounters(NodePos pos) {
        return inspect.deviceCounters(pos);
    }

    /** What is on the network of a switch, and what the routers there call those devices. */
    public record Segment(List<Router.Device> devices, Map<DeviceId, String> names) {
    }

    public Segment segmentOf(NodePos pos) {
        return inspect.segmentOf(pos);
    }

    public boolean idleInterface(NodePos pos) {
        return inspect.idleInterface(pos);
    }

    public List<NodePos> routerPositions() {
        return inspect.routerPositions();
    }

    public boolean hasDevicePassword(NodePos pos) {
        return inspect.hasDevicePassword(pos);
    }

    public record Client(int hostId, String interfaceName, DeviceId device) {
    }

    public List<Client> clients(NodePos pos) {
        return inspect.clients(pos);
    }

    // ---- refresh: derived state ----

    static String holder(NodePos pos, int port) {
        return pos + "#" + port;
    }

    String owner(NodePos router) {
        var owner = graph.get(router).attribute("owner");
        return owner.isEmpty() ? "router:" + router : owner;
    }

    /** What a router port is set to; for a home router, what its two sides really use. */
    PortConfig config(PortRef port) {
        return homes.config(port, routers.get(port.pos()));
    }

    LeasePool pool(PortRef port) {
        var state = routers.get(port.pos());
        var home = homes.get(port.pos());
        return home != null && home.lan == port.face() ? state.homeLeases : state.leases[port.face()];
    }

    RouterRole role(NodePos router) {
        var spec = graph.get(router);
        return spec == null ? RouterRole.ROUTED : RouterRole.of(spec);
    }

    long tickNow() {
        return now;
    }

    long wallNow() {
        return wallClock.getAsLong();
    }

    /** The stretches a frame goes from one port to another: one inside a segment; null when there is no way. */
    List<PortRef[]> legs(PortRef from, PortRef to) {
        var segment = topology.segmentOf(from);
        return segment != null && topology.segmentOf(to) == segment
                ? List.<PortRef[]>of(new PortRef[] { from, to }) : null;
    }

    /** The attachment points between two ports. */
    List<PortRef> path(PortRef from, PortRef to) {
        return legs(from, to) == null ? List.of() : topology.path(from, to);
    }

    /** A packet a router takes in and drops without telling the sender. */
    void routerRefused(PortRef in, DropReason reason) {
        forwarding.count(reason);
        routers.get(in.pos()).counters[in.face()].drops++;
        linkStats.drop(derived.portKey(in), reason);
    }

    void notice(DeviceId router, String kind, String subject, String detail) {
        if (!lineObservers.isEmpty()) notices.add(new LineNotice(router, kind, subject, detail));
    }

    void lineChanged(LineSession session, boolean attached) {
        notice(session.access(), "line", session.id(), attached ? "attached" : "detached");
    }

    private void tellNotices() {
        if (notices.isEmpty()) return;
        var batch = List.copyOf(notices);
        notices.clear();
        for (var observer : lineObservers) later(() -> batch.forEach(observer));
    }

    /**
     * Whether nothing is exchanged by itself between two routers: a border or an access router is one of them,
     * their owners differ and they do not trust each other.
     */
    boolean separated(NodePos a, NodePos b) {
        var first = role(a);
        var second = role(b);
        if (first != RouterRole.BORDER && second != RouterRole.BORDER
                && first != RouterRole.ACCESS && second != RouterRole.ACCESS) {
            return false;
        }
        return !allied(a, b);
    }

    /** One owner, or two routers which trust each other. */
    boolean allied(NodePos a, NodePos b) {
        return owner(a).equals(owner(b))
                || routers.get(a).trusted.contains(devices.get(b)) && routers.get(b).trusted.contains(devices.get(a));
    }

    /** Puts something the engine remembers about a block into its node, without the network being worked out again. */
    void note(NodePos pos, String key, String value) {
        var spec = graph.get(pos);
        if (spec == null || spec.attribute(key).equals(value)) return;
        var attributes = new LinkedHashMap<>(spec.attributes());
        attributes.put(key, value);
        graph.put(new NodeSpec(pos, spec.kind(), spec.medium(), spec.faceMask(), attributes));
    }

    /** Whether the network on that side of a router is a provider's. */
    public boolean providerAt(NodePos pos, int face) {
        return locked(() -> {
            derived.refresh();
            var segment = face < 0 ? null : topology.segmentOf(new PortRef(pos, face));
            return segment != null && providers.present(segment);
        });
    }

    /**
     * The peer a neighbour on one port of a border router is: the one whose routes name that port and an address of
     * the neighbour, so that two links to the same neighbour are told apart.
     */
    String peerName(PortRef port, NodePos neighbour) {
        var version = borders.generation() + " " + topologySerial + " " + routeComputations;
        if (!version.equals(peerNamesFor)) {
            peerNames.clear();
            peerNamesFor = version;
        }
        return peerNames.computeIfAbsent(Capacity.name(port) + " " + neighbour, key -> {
            var addresses = new HashSet<Ip4>();
            var segment = topology.segmentOf(port);
            if (segment != null) {
                for (var member : segment.members) {
                    if (member.face() >= 0 && member.pos().equals(neighbour) && active(member)) {
                        addresses.add(config(member).address().address());
                    }
                }
            }
            var me = devices.get(port.pos());
            long wall = wallClock.getAsLong();
            for (var peer : borders.peers(me)) {
                for (var entry : borders.peerRoutes(me, peer, wall)) {
                    if (entry.port() == port.face() && addresses.contains(entry.nextHop())) return peer;
                }
            }
            return "unknown-" + devices.get(neighbour);
        });
    }

    boolean sameOwner(NodePos router, NodePos other) {
        var spec = graph.get(other);
        return spec != null && spec.attribute("owner").equals(graph.get(router).attribute("owner"));
    }

    /** Whether the card is a wired device of the router's owner on that port's network. */
    boolean ownCard(NodePos router, PortRef port, DeviceId card) {
        var segment = topology.segmentOf(port);
        if (segment == null) return false;
        for (var member : members.getOrDefault(segment.id, List.of())) {
            if (member.iface.device.equals(card)) return !member.iface.wireless && sameOwner(router, member.iface.pos);
        }
        return false;
    }

    /** As {@link #ownCard}, for a neighbouring router. */
    boolean ownRouter(NodePos router, PortRef port, NodePos neighbour) {
        return topology.segmentOf(port) != null && sameOwner(router, neighbour);
    }

    /** The home router an interface reaches the world through, or null. */
    NodePos behindHome(NetIf iface) {
        if (!iface.up || iface.gateway == null) return null;
        var segment = topology.segmentOf(iface.port());
        if (segment == null) return null;
        for (var port : segment.members) {
            if (port.face() < 0 || !homes.inside(port) || !active(port)) continue;
            if (config(port).address().address().equals(iface.gateway)) return port.pos();
        }
        return null;
    }

    /** Whether a call of {@code from} to this address still arrives at the telephone {@code to}. */
    boolean reaches(HostStack from, Ip4 address, int port, HostStack to) {
        derived.refresh();
        if (!from.running() || !to.running()) return false;
        var walk = callWalk(from, address, port, to);
        return walk != null;
    }

    private PathWalk.Result callWalk(HostStack from, Ip4 address, int port, HostStack to) {
        for (var iface : to.interfaces.values()) {
            if (iface.usableAddress() == null) continue;
            var walk = pathWalk.walk(from, address, port, iface);
            if (walk.reason == null && walk.end != null && walk.end.host() == to) return walk;
        }
        return null;
    }

    /**
     * Takes what a call needs for one tick on the way from one telephone to the other. False when a link has no
     * room for it; a way which does not exist at all is not congestion.
     */
    boolean carry(HostStack from, Ip4 address, int port, HostStack to, String flow, int bytes) {
        derived.refresh();
        var walk = callWalk(from, address, port, to);
        if (walk == null) return true;
        long start = now * TICK_US;
        for (var step : walk.steps) {
            var shared = capacity.route(step.from(), step.to(), step.radioFrom(), step.radioTo(), step.forwarding());
            long leaves = capacity.links.reserve(shared.keys(), shared.limits(), flow, bytes, start);
            if (leaves < 0 || leaves - start > 300_000) return false;
            // On a customer line the call counts as voice.
            var wire = lines.crossing(step.from(), step.to());
            if (wire != null) {
                var session = wire.session();
                boolean down = step.from().equals(wire.accessPort());
                var open = routers.get(wire.accessPort().pos()).rules.open();
                long verdict = book.admit(session.access(), session.customer(), down, CustomerBook.Kind.VOICE, false,
                        open, bytes, wallNow(), now);
                if (verdict == CustomerBook.RATE_LIMITED) return false;
                if (verdict >= 0) {
                    forwarding.used(session.access(), session.customer(), book.find(session.access(), session.customer()), down,
                            CustomerBook.Kind.VOICE, false, bytes);
                }
            }
        }
        return true;
    }

    /** How others see a port of a computer: the home router's address and port, or its own. */
    public record Endpoint(Ip4 address, int port) {
    }

    public Endpoint outside(int hostId, Proto proto, int port) {
        return locked(() -> {
            derived.refresh();
            var host = hosts.get(hostId);
            if (host == null) return null;
            for (var iface : host.interfaces.values()) {
                var own = iface.usableAddress();
                if (own == null) continue;
                var router = behindHome(iface);
                var home = router == null ? null : homes.get(router);
                if (home == null || home.uplink == null) return new Endpoint(own, port);
                var mapping = routers.get(router).nat.of(proto, own, port);
                return new Endpoint(home.uplink.address().address(), mapping == null ? port : mapping.outsidePort());
            }
            return null;
        });
    }

    /** A router port that can carry traffic. */
    boolean active(PortRef port) {
        var state = routers.get(port.pos());
        if (state == null) return false;
        var config = config(port);
        return config.enabled() && config.address() != null && topology.linked(port)
                && !conflictedPorts.contains(port) && !providers.shut(port);
    }

    final java.util.Set<PortRef> conflictedPorts = new java.util.HashSet<>();

    // ---- sending ----

    static void log(String message, RuntimeException e) {
        System.getLogger("trunkline").log(System.Logger.Level.ERROR, message, e);
    }

    // ---- a block follows the customer ----

    /** The player whose home router {@code device} is, if a block of it at this router is a block of them; or "". */
    String customerOwner(NodePos access, DeviceId device) {
        if (role(access) != RouterRole.ACCESS) return "";
        for (var pos : routers.keySet()) {
            if (!device.equals(devices.get(pos))) continue;
            // A managed router is the provider's own, so its block is for that line only.
            var owner = graph.get(pos).attribute("owner");
            return role(pos) != RouterRole.HOME || managed(pos) || owner.equals(owner(access)) ? "" : owner;
        }
        return "";
    }

    /**
     * Restoring a customer restores the player, at every access router of the provider. {@code remembered} is the
     * player the lifted block followed, or "".
     */
    void restore(NodePos access, DeviceId device, String remembered) {
        var owner = customerOwner(access, device);
        if (owner.isEmpty()) owner = remembered;
        if (owner.isEmpty()) return;
        var provider = owner(access);
        for (var entry : routers.entrySet()) {
            var at = entry.getKey();
            if (!at.equals(access) && (provider.isEmpty() || !owner(at).equals(provider))) continue;
            var id = devices.get(at);
            for (var row : new java.util.TreeMap<>(book.blocked(id)).entrySet()) {
                if (!row.getValue().equals(owner)) continue;
                book.unblock(id, row.getKey());
                if (!at.equals(access)) {
                    entry.getValue().revision++;
                    tellDevice(id, null, "config");
                }
            }
        }
    }

    // ---- warnings ----

    /** Another owner's provider holds the cable on {@code side}; {@code owner} may be empty. */
    public record ProviderTaken(int side, String owner, NodePos by) {
    }

    /** Another router also gives out addresses on the network of {@code side}. */
    public record SecondAddressGiver(int side, NodePos other, String name, boolean sameOwner) {
    }

    public ProviderTaken providerTaken(NodePos router) {
        return derived.providerTaken(router);
    }

    public SecondAddressGiver secondAddressGiver(NodePos router) {
        return derived.secondAddressGiver(router);
    }

    // ---- tick ----

    /** Advances the network. {@code tickNumber} is the server tick counter; it may restart after a reload. */
    public void tick(long tickNumber) {
        run(() -> {
            now += lastTickNumber == Long.MIN_VALUE ? 1 : Math.max(0, tickNumber - lastTickNumber);
            lastTickNumber = tickNumber;
            long started = nanos.getAsLong();
            icmpBudget = limits.icmpErrorsPerTick;
            counters.tick();
            var routesMayDiffer = checkCarriers();
            checkEnds();
            derived.refresh();
            lines.tick(now);
            if (routesMayDiffer) routing.updateRoutes();
            capacity.links.advance(now * TICK_US);
            if (now % 200 == 0) routers.values().forEach(state -> state.nat.expire(now));
            forwarding.deliverDue(now * TICK_US, started);
            runHosts(started);
            try {
                phones.tick();
            } catch (RuntimeException e) {
                log("Ticking the telephones failed", e);
            }
            try {
                faxes.tick();
            } catch (RuntimeException e) {
                log("Ticking the fax lines failed", e);
            }
            // Router leases are expired where they are used; only the registry's records need a clock.
            if (now % 20 == 0) registry.expire(now);
            if (now % BUSY_WINDOW == 0) {
                hopsBefore = hopsBy;
                hopsBy = new HashMap<>();
            }
            tellNotices();
            Stats.shared().time("net.tick", nanos.getAsLong() - started);
        });
    }

    /** Looks at the hosts which have something due, as long as the tick's time allows. */
    void runHosts(long started) {
        var due = new LinkedHashMap<HostStack, Boolean>();
        // Those which waited come first, in the order they were left.
        for (var late : deferred) due.put(late, true);
        var first = due.size();
        deferred.clear();
        while (!alarms.isEmpty() && alarms.peek().tick <= now) {
            var alarm = alarms.poll();
            var at = alarmAt.get(alarm.host.id);
            if (at == null || at != alarm.tick || hosts.get(alarm.host.id) != alarm.host) continue;
            alarmAt.remove(alarm.host.id);
            due.put(alarm.host, true);
        }
        for (var host : listening) due.putIfAbsent(host, false);
        var order = new ArrayList<>(due.keySet());
        order.subList(first, order.size()).sort((a, b) -> Long.compare(a.order, b.order));
        for (int i = 0; i < order.size(); i++) {
            if (i > 0 && i % HOSTS_PER_CLOCK == 0 && forwarding.overTime(started)) {
                // The rest keep their turn, first thing next tick.
                deferred.addAll(order.subList(i, order.size()));
                Stats.shared().count("net.deferred", order.size() - i);
                return;
            }
            var host = order.get(i);
            // One host's fault must not stop the others, or the server.
            try {
                if (hosts.get(host.id) != host) continue;
                if (host.running()) dhcp.tickDhcp(host);
                derived.refresh();
                host.tick(now);
                var listener = host.listener();
                if (listener != null) listener.tick(now);
                alarm(host, Math.max(now + 1, Math.min(host.nextWake(), dhcp.dhcpNext(host))));
            } catch (RuntimeException e) {
                log("Ticking host " + host.id + " failed", e);
                alarm(host, now + 20);
            }
        }
    }

    /** Has the host looked at in the tick {@code tick}, or sooner if it already was to be. */
    void alarm(HostStack host, long tick) {
        if (tick == Long.MAX_VALUE) return;
        long at = Math.max(tick, now);
        var already = alarmAt.get(host.id);
        if (already != null && already <= at) return;
        alarmAt.put(host.id, at);
        alarms.add(new Alarm(at, host));
        // Entries replaced by an earlier one stay behind until their tick; not too many of them.
        if (alarms.size() > 4 * alarmAt.size() + LIMITER_ENTRIES) {
            alarms.clear();
            alarmAt.forEach((id, when) -> alarms.add(new Alarm(when, hosts.get(id))));
        }
    }

    /**
     * Notices what the carriers' records changed: agreements running out, and settings changed through the objects
     * handed out. Returns whether routes may differ.
     */
    boolean checkCarriers() {
        boolean routes = transit.takeRoutesChanged() || routesStale;
        routesStale = false;
        // Passes and leases which ended or changed: interfaces choose their base again. Cheap until one is due.
        if (baseAccess.takeChanged()) derived.invalidate(Derived.Reason.WIRELESS);
        borders.expire(wallClock.getAsLong());
        if (borders.generation() != borderGeneration) {
            borderGeneration = borders.generation();
            routes = true;
        }
        return routes;
    }

    /** Tells of the services whose time ran out. */
    void checkEnds() {
        for (var end : book.ended(wallClock.getAsLong())) tellDevice(end.router(), end.device(), "ended");
    }

    // ---- carriers, monitoring, scheduling ----
    // Callers use these inside locked(..); the objects do not lock themselves.

    public Transit transit() {
        return transit;
    }

    /** The records of all routers; inside {@code locked(..)} only, as the engine does not. */
    public CustomerBook book() {
        return book;
    }

    public Suggestions suggestions() {
        return suggestions;
    }

    /** The preferences of one router. Routes are looked at again only when one of them is changed. */
    public Preferences preferences(DeviceId router) {
        return locked(() -> preferences.computeIfAbsent(router, key -> new Preferences(() -> routesStale = true)));
    }

    public LinkStats linkStats() {
        return linkStats;
    }

    /** Wireless cards pick their base again in the tick after something in it was changed. */
    public BaseAccess baseAccess() {
        return baseAccess;
    }

    // ---- what devices tell their computers ----

    /** The customers attached to access routers. */
    public Lines lines() {
        return lines;
    }

    /** Which computers the owner of a device lets change it. */
    public ComputerRights rights() {
        return rights;
    }

    /** Routes and transit rules of border routers. */
    public BorderTable borders() {
        return borders;
    }

    public List<LinkView> links(DeviceId device) {
        return inspect.links(device);
    }

    /** As {@link #positionOf}, for callers outside the engine. */
    public NodePos blockOf(DeviceId device) {
        return locked(() -> positionOf(device));
    }

    /** The block which has a device id, or null. */
    NodePos positionOf(DeviceId device) {
        for (var entry : devices.entrySet()) {
            if (entry.getValue().equals(device)) return entry.getKey();
        }
        return null;
    }

    public AutoCloseable observeLines(Consumer<LineNotice> observer) {
        run(() -> lineObservers.add(observer));
        return () -> run(() -> lineObservers.remove(observer));
    }

    /**
     * A router was changed ("config", client null), a client "client_joined" or "client_left" it, or a client's
     * service was changed ("service"), ran out of time ("ended") or of data ("used_up").
     */
    public record DeviceNotice(DeviceId router, DeviceId client, String what) {
    }

    /** Told under the engine lock: the observer may only queue something. Closing the result stops it. */
    public AutoCloseable observeDevices(Consumer<DeviceNotice> observer) {
        return locked(() -> {
            deviceObservers.add(observer);
            return () -> run(() -> deviceObservers.remove(observer));
        });
    }

    void tellDevice(DeviceId router, DeviceId client, String what) {
        if (deviceObservers.isEmpty()) return;
        var notice = new DeviceNotice(router, client, what);
        for (var observer : List.copyOf(deviceObservers)) observer.accept(notice);
    }

    public BackboneBudget backboneBudget() {
        return backbone;
    }

    /** The server's homepage, offered where a network suggests none; "" for none. */
    public void homeFallback(String page) {
        homeFallback = page == null ? "" : page;
    }

    public String homeFallback() {
        return homeFallback;
    }

    /** What the network serving this device suggests; {@link Suggestions.Suggestion#NONE} if it has none. */
    public Suggestions.Suggestion suggestionFor(DeviceId device) {
        return locked(() -> {
            derived.refresh();
            for (var member : byDevice.getOrDefault(device, List.of())) {
                var servers = derived.dhcpServers(member.iface);
                if (!member.iface.linked || servers.isEmpty()) continue;
                // The router it goes through, or the first which could have served it.
                var mine = servers.stream()
                        .filter(p -> config(p).address().address().equals(member.iface.gateway))
                        .findFirst().orElse(servers.getFirst());
                return suggestions.of(devices.get(mine.pos()));
            }
            return Suggestions.Suggestion.NONE;
        });
    }

    /** Asks for the host to be looked at in tick {@code tick}. Every new per-host timer goes through this. */
    public void wake(HostStack host, long tick) {
        run(() -> {
            if (hosts.get(host.id) == host) alarm(host, tick);
        });
    }

    /** Whether a computer which is on sits at this position (for lights and monitoring, without a diagnosis). */
    public boolean hasRunningComputer(NodePos pos) {
        return locked(() -> {
            var iface = wired.get(pos);
            var host = iface == null ? null : hosts.get(iface.hostId);
            return host != null && host.running();
        });
    }

    /** Changes whenever the worked-out network changes; observers compare segments only then. */
    public long topologyVersion() {
        return locked(() -> {
            derived.refresh();
            return topologySerial;
        });
    }

    // ---- router facade ----

    public Router router(NodePos pos) {
        return locked(() -> {
            if (!routers.containsKey(pos)) throw new NetException("not_found", "no router there");
            return new RouterFacade(this, pos);
        });
    }

    // ---- device passwords and provisioning ----

    public void setDevicePassword(NodePos pos, byte[] password) {
        access.setDevicePassword(pos, password);
    }

    public void adoptDevicePassword(NodePos pos, byte[] salt, byte[] hash) {
        access.adoptDevicePassword(pos, salt, hash);
    }

    public void setHomePassword(NodePos pos, byte[] password) {
        access.setHomePassword(pos, password);
    }

    public Object homePasswordStamp(NodePos pos) {
        return access.homePasswordStamp(pos);
    }

    public boolean checkHomePassword(NodePos pos, byte[] password) {
        return access.checkHomePassword(pos, password);
    }

    public boolean isHomeUnlocked(int hostId, NodePos pos) {
        return access.isHomeUnlocked(hostId, pos);
    }

    public boolean managed(NodePos pos) {
        return access.managed(pos);
    }

    public boolean removalProtected(NodePos pos) {
        return access.removalProtected(pos);
    }

    // ---- whose cable it is (cables contract, section 5) ----

    public void setCableOwner(NodePos pos, String owner) {
        cables.setCableOwner(pos, owner);
    }

    public String cableOwner(NodePos pos) {
        return cables.cableOwner(pos);
    }

    public String cableProtected(NodePos pos) {
        return cables.cableProtected(pos);
    }

    public String cableProtected(NodePos pos, int side) {
        return cables.cableProtected(pos, side);
    }

    public String cableForeign(NodeSpec next, String player) {
        return cables.cableForeign(next, player);
    }

    public String protectedTower(NodePos pos) {
        return cables.protectedTower(pos);
    }

    public Object devicePasswordStamp(NodePos pos) {
        return access.devicePasswordStamp(pos);
    }

    public boolean checkDevicePassword(NodePos pos, byte[] password) {
        return access.checkDevicePassword(pos, password);
    }

    public boolean unlockDevice(int hostId, NodePos pos, byte[] password) {
        return access.unlockDevice(hostId, pos, password);
    }

    public boolean consumeHashBudget(int hostId, int iterations) {
        return access.consumeHashBudget(hostId, iterations);
    }

    public void keepUnlocked(int hostId, NodePos pos) {
        access.keepUnlocked(hostId, pos);
    }

    public boolean staticInterface(DeviceId device) {
        return access.staticInterface(device);
    }

    public boolean isUnlocked(int hostId, NodePos pos) {
        return access.isUnlocked(hostId, pos);
    }

    public void setProvision(int hostId, String role, Map<String, Object> config) {
        access.setProvision(hostId, role, config);
    }

    public void setProvision(DeviceId device, String role, Map<String, Object> config) {
        access.setProvision(device, role, config);
    }

    // ---- diagnostics ----

    public List<Check> diagnose(int fromHost, Ip4 destination, int port) {
        return inspect.diagnose(fromHost, destination, port);
    }

    public List<Check> diagnoseDevice(NodePos pos) {
        return inspect.diagnoseDevice(pos);
    }

    // ---- a device which is taken along (internet contract section 14) ----

    public Tree exportDevice(NodePos pos) {
        return transfer.exportDevice(pos);
    }

    public void importDevice(NodePos pos, Tree kept) {
        transfer.importDevice(pos, kept);
    }

    public boolean keepsNothing(NodePos pos, Map<String, String> defaults) {
        return transfer.keepsNothing(pos, defaults);
    }

    public boolean secured(NodePos pos) {
        return transfer.secured(pos);
    }

    public void unsecure(NodePos pos) {
        transfer.unsecure(pos);
    }

    public void resetDevice(NodePos pos, Map<String, String> defaults) {
        transfer.resetDevice(pos, defaults);
    }

    public void discardDevice(DeviceId id) {
        transfer.discardDevice(id);
    }

    // ---- persistence ----

    public Tree save() {
        return persistence.save();
    }

    public static NetEngine load(NetLimits limits, long seed, EventSink sink, Tree stored) {
        return Persistence.load(limits, seed, sink, stored);
    }
}
