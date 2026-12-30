package dev.trunkline.core.engine;

import dev.trunkline.core.addr.DeviceId;
import dev.trunkline.core.graph.NodePos;
import dev.trunkline.core.persist.Tree;
import dev.trunkline.core.registry.DnsNames;
import dev.trunkline.core.service.CustomerBook;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.LongSupplier;

/**
 * Who may use an access point or tower: the key as today, or subscribers of carriers it leases to. Holds the
 * leases and the admissions of subscribers, whose signed passes the mod has verified. Called under the engine lock.
 *
 * <p>Owner: carrier (internet contract section 7).
 */
public final class BaseAccess {
    public enum Mode {
        KEY, CARRIERS
    }

    /**
     * What a tower owner gives one carrier. Rate in bytes a second (0 none), allowance in bytes (-1 none),
     * {@code until} in UTC epoch milliseconds (0 never). {@code revision} counts its changes.
     */
    public record Lease(String carrier, long rate, long allowance, long until, boolean suspended, boolean announce,
            long up, long down, long revision) {
        /** The word of a customer record: "blocked", "ended", "used_up" or "active"; the first that holds. */
        public String state(long now) {
            if (suspended) return "blocked";
            if (until != 0 && now >= until) return "ended";
            return allowance == 0 ? "used_up" : "active";
        }
    }

    /** What to change of a lease; null and 0 leave it as it is. {@code blocked} suspends it. */
    public record Change(Long rate, Long allowance, Long until, Boolean blocked, Boolean announce, long addBytes,
            long addSeconds) {
    }

    /** The lease as the change left it; {@code repeated} when the request had been applied before. */
    public record Changed(Lease lease, boolean repeated) {
    }

    public record Subscriber(UUID sim, String carrier, String number, long up, long down, long lastSeen) {
    }

    /** A lease changed: {@code state} is "active", "used_up", "ended", "blocked" or "removed". */
    public record Notice(NodePos base, String carrier, String state) {
    }

    public static final int MAX_SUBSCRIBERS = 128;
    public static final int MAX_ADMISSIONS = 4096;
    private static final long MIN_BURST = 9_000;

    private record Client(int host, String iface) {
    }

    private record Admission(UUID sim, String carrier, String number, long expires) {
    }

    private static final class Let {
        Lease lease;
        double tokens;
        long filled;
        boolean ended;

        Let(Lease lease) {
            this.lease = lease;
        }

        boolean open(long now) {
            return !lease.suspended() && (lease.until() == 0 || now < lease.until()) && lease.allowance() != 0;
        }
    }

    /** The receipts of one base are kept as a router keeps its own, under a single id. */
    private static final DeviceId RECEIPTS = new DeviceId(1);

    private static final class Base {
        Mode mode = Mode.KEY;
        final Map<String, Let> leases = new TreeMap<>();
        /** The least recently busy first. Not saved. */
        final LinkedHashMap<UUID, Subscriber> subscribers = new LinkedHashMap<>(16, 0.75f, true);
        final CustomerBook receipts = new CustomerBook();
        long revision;
    }

    private final Function<NodePos, String> ownCarrier;
    private final Map<NodePos, Base> bases = new TreeMap<>();
    private final Map<Client, Admission> admissions = new HashMap<>();
    private final List<Consumer<Notice>> observers = new ArrayList<>();
    private int maxLeases = 16;
    private LinkStats stats;
    private LongSupplier clock = System::currentTimeMillis;
    private long deadline = Long.MAX_VALUE;
    private boolean changed;

    /** @param ownCarrier the carrier a base announces itself, or "". */
    public BaseAccess(Function<NodePos, String> ownCarrier) {
        this.ownCarrier = ownCarrier;
    }

    /** Where traffic is counted and alerts are raised, and the wall clock ends are measured against. */
    public void attach(LinkStats linkStats, LongSupplier wallClock) {
        stats = linkStats;
        clock = wallClock;
    }

    /** {@code network.leasesPerBase}. */
    public void maxLeases(int leases) {
        maxLeases = Math.max(0, leases);
    }

    /** Told of every change of a lease, under the engine lock. Closing the result stops it. */
    public AutoCloseable observe(Consumer<Notice> observer) {
        observers.add(observer);
        return () -> observers.remove(observer);
    }

    private void tell(NodePos base, String carrier, String state) {
        var notice = new Notice(base, carrier, state);
        for (var observer : List.copyOf(observers)) observer.accept(notice);
    }

    /** Why the interface may not use the base: "" if it may, else "carrier_denied", "restricted" or "suspended". */
    public String refusal(int host, String iface, NodePos base, long now) {
        var here = bases.get(base);
        if (here == null || here.mode == Mode.KEY) return "";
        var admission = admissions.get(new Client(host, iface));
        if (admission == null || now >= admission.expires()) return "carrier_denied";
        if (admission.carrier().equals(ownCarrier.apply(base))) return "";
        var let = here.leases.get(admission.carrier());
        if (let == null) return "carrier_denied";
        if (let.lease.suspended()) return "suspended";
        return let.open(now) ? "" : "restricted";
    }

    /** Whether this interface may associate with the base. */
    public boolean admits(int host, String iface, NodePos base, long now) {
        return refusal(host, iface, base, now).isEmpty();
    }

    /** The lease whose allowance pays for this interface here, or null. */
    private Let paying(int host, String iface, NodePos base) {
        var here = bases.get(base);
        var admission = here == null ? null : admissions.get(new Client(host, iface));
        if (admission == null || admission.carrier().equals(ownCarrier.apply(base))) return null;
        return here.leases.get(admission.carrier());
    }

    /** Whether the carrier's lease here has room in its rate for a packet of this size. */
    public boolean room(int host, String iface, NodePos base, int bytes, long now) {
        var let = paying(host, iface, base);
        if (let == null || let.lease.rate() == 0) return true;
        long rate = let.lease.rate();
        long burst = Math.max(MIN_BURST, rate * 2);
        if (let.filled == 0) let.tokens = burst;
        else if (now > let.filled) let.tokens = Math.min(burst, let.tokens + (now - let.filled) * (double) rate / 1000);
        let.filled = now;
        return let.tokens >= Math.min(bytes, burst);
    }

    /** Bytes that passed between the interface and the base. */
    public void charged(int host, String iface, NodePos base, int bytes, boolean up, long now) {
        var here = bases.get(base);
        var admission = here == null ? null : admissions.get(new Client(host, iface));
        if (admission == null) return;
        var old = here.subscribers.get(admission.sim());
        here.subscribers.put(admission.sim(), new Subscriber(admission.sim(), admission.carrier(), admission.number(),
                (old == null ? 0 : old.up()) + (up ? bytes : 0), (old == null ? 0 : old.down()) + (up ? 0 : bytes), now));
        if (here.subscribers.size() > MAX_SUBSCRIBERS) {
            var idle = here.subscribers.keySet().iterator();
            idle.next();
            idle.remove();
        }
        var let = paying(host, iface, base);
        if (let == null) return;
        var lease = let.lease;
        long left = lease.allowance() < 0 ? -1 : Math.max(0, lease.allowance() - bytes);
        let.lease = new Lease(lease.carrier(), lease.rate(), left, lease.until(), lease.suspended(), lease.announce(),
                lease.up() + (up ? bytes : 0), lease.down() + (up ? 0 : bytes), lease.revision());
        if (lease.rate() > 0) let.tokens -= bytes;
        var key = new LinkStats.Key(LinkStats.Kind.LEASE, base.toString(), lease.carrier());
        if (stats != null) stats.traffic(key, up ? bytes : 0, up ? 0 : bytes);
        if (left == 0 && lease.allowance() > 0) {
            changed = true;
            if (stats != null) stats.alert(key, LinkStats.AlertKind.EXHAUSTED);
            tell(base, lease.carrier(), "used_up");
        }
    }

    /** A verified pass for an interface, good until {@code expiresMillis}. */
    public void setSubscriber(int host, String iface, UUID sim, String carrier, String number, long expiresMillis) {
        var client = new Client(host, iface);
        if (admissions.size() >= MAX_ADMISSIONS && !admissions.containsKey(client)) {
            throw new NetException("full", "too many subscribers at once");
        }
        // One SIM is in one place: an older interface of it loses its admission.
        admissions.entrySet().removeIf(e -> e.getValue().sim().equals(sim) && !e.getKey().equals(client));
        var next = new Admission(sim, carrier, number, expiresMillis);
        if (next.equals(admissions.put(client, next))) return;
        changed = true;
        deadline = Math.min(deadline, expiresMillis);
    }

    public void clearSubscriber(int host, String iface) {
        if (admissions.remove(new Client(host, iface)) != null) changed = true;
    }

    public Mode mode(NodePos base) {
        var here = bases.get(base);
        return here == null ? Mode.KEY : here.mode;
    }

    public void setMode(NodePos base, Mode mode) {
        var here = bases.computeIfAbsent(base, key -> new Base());
        here.mode = mode;
        if (mode == Mode.KEY && here.leases.isEmpty() && here.subscribers.isEmpty()
                && !here.receipts.holds(RECEIPTS)) {
            bases.remove(base);
        }
        changed = true;
    }

    private static Lease checked(Lease lease) {
        if (lease.carrier() == null || !DnsNames.isHostName(lease.carrier())) {
            throw new NetException("invalid", "a carrier is named by its domain");
        }
        CustomerBook.checkLimits(lease.rate(), lease.allowance(), lease.until()); // the limits of a record
        return lease;
    }

    /** Adds or changes a lease; its counters and suspension stay. */
    public void setLease(NodePos base, String carrier, long rate, long allowance, long until, boolean announce) {
        change(base, carrier, new Change(rate, allowance, until, null, announce, 0, 0), CustomerBook.Options.NONE,
                clock.getAsLong());
    }

    /**
     * Makes or changes a lease: all of it, or nothing. A request with an id is applied once; {@code addBytes} and
     * {@code addSeconds} need one.
     */
    public Changed change(NodePos base, String carrier, Change change, CustomerBook.Options options, long now) {
        var here = bases.get(base);
        var subject = "carrier:" + carrier;
        var request = options.requestId() == null ? null : CustomerBook.checkRequestId(options.requestId());
        if (request != null && here != null) {
            var receipt = here.receipts.repeated(RECEIPTS, request, subject, change.toString());
            if (receipt != null) return new Changed(leaseOf(receipt.result()), true);
        }
        if (request == null && (change.addBytes() != 0 || change.addSeconds() != 0)) {
            throw new NetException("invalid", "addBytes and addSeconds need a requestId");
        }
        var let = here == null ? null : here.leases.get(carrier);
        var old = let == null ? null : let.lease;
        if (options.revision() != -1 && options.revision() != (old == null ? 0 : old.revision())) {
            throw new NetException("stale_revision", "the lease has changed since you read it");
        }
        if (request != null && here != null) here.receipts.room(RECEIPTS, now);
        long rate = change.rate() != null ? change.rate() : old == null ? 0 : old.rate();
        long allowance = change.allowance() != null ? change.allowance() : old == null ? -1 : old.allowance();
        long until = change.until() != null ? change.until() : old == null ? 0 : old.until();
        if (change.addBytes() != 0) allowance = CustomerBook.addBytes(allowance, change.addBytes());
        if (change.addSeconds() != 0) until = CustomerBook.addSeconds(until, change.addSeconds(), now);
        boolean suspended = change.blocked() != null ? change.blocked() : old != null && old.suspended();
        boolean announce = change.announce() != null ? change.announce() : old == null || old.announce();
        var next = checked(new Lease(carrier, rate, allowance, until, suspended, announce,
                old == null ? 0 : old.up(), old == null ? 0 : old.down(), 0));
        if (old == null && (here == null ? 0 : here.leases.size()) >= maxLeases) {
            throw new NetException("limit", "at most " + maxLeases + " leases");
        }
        // Everything is checked; from here on nothing fails.
        if (here == null) here = bases.computeIfAbsent(base, key -> new Base());
        next = new Lease(carrier, rate, allowance, until, suspended, announce, next.up(), next.down(),
                ++here.revision);
        if (let == null) {
            let = new Let(next);
            here.leases.put(carrier, let);
        }
        let.lease = next;
        let.filled = 0;
        let.ended = false;
        if (request != null) {
            here.receipts.keep(RECEIPTS, request, subject, change.toString(), leaseTree(next), now);
        }
        updated(base, let);
        return new Changed(next, false);
    }

    private Let require(NodePos base, String carrier) {
        var here = bases.get(base);
        var let = here == null ? null : here.leases.get(carrier);
        if (let == null) throw new NetException("not_found", "no lease for that carrier");
        return let;
    }

    public void suspendLease(NodePos base, String carrier, boolean suspended) {
        require(base, carrier);
        change(base, carrier, new Change(null, null, null, suspended, null, 0, 0), CustomerBook.Options.NONE,
                clock.getAsLong());
    }

    public void removeLease(NodePos base, String carrier) {
        removeLease(base, carrier, -1);
    }

    /** Removes a lease if it is at {@code revision} (-1 any) and answers it as it was. */
    public Lease removeLease(NodePos base, String carrier, long revision) {
        var old = require(base, carrier).lease;
        if (revision != -1 && revision != old.revision()) {
            throw new NetException("stale_revision", "the lease has changed since you read it");
        }
        bases.get(base).leases.remove(carrier);
        changed = true;
        deadlines();
        tell(base, carrier, "removed");
        return old;
    }

    private void updated(NodePos base, Let let) {
        changed = true;
        deadlines();
        tell(base, let.lease.carrier(), let.lease.state(clock.getAsLong()));
    }

    public List<Lease> leases(NodePos base) {
        var here = bases.get(base);
        return here == null ? List.of() : here.leases.values().stream().map(l -> l.lease).toList();
    }

    /** The carriers this base announces besides its own. */
    public List<String> announced(NodePos base) {
        var here = bases.get(base);
        if (here == null || here.mode == Mode.KEY) return List.of();
        long now = clock.getAsLong();
        return here.leases.values().stream().filter(l -> l.lease.announce() && l.open(now))
                .map(l -> l.lease.carrier()).toList();
    }

    public List<Subscriber> subscribers(NodePos base) {
        var here = bases.get(base);
        return here == null ? List.of() : List.copyOf(here.subscribers.values());
    }

    /** The base block was removed or changed its owner. */
    public void forget(NodePos base) {
        if (bases.remove(base) == null) return;
        changed = true;
        deadlines();
    }

    private void deadlines() {
        long next = Long.MAX_VALUE;
        for (var here : bases.values()) {
            for (var let : here.leases.values()) {
                if (let.lease.until() != 0 && !let.ended) next = Math.min(next, let.lease.until());
            }
        }
        for (var admission : admissions.values()) next = Math.min(next, admission.expires());
        deadline = next;
    }

    /** Ends passes and leases whose time has run out. Cheap until one is due. */
    private void sweep() {
        long now = clock.getAsLong();
        if (now < deadline) return;
        if (admissions.values().removeIf(a -> now >= a.expires())) changed = true;
        var due = new ArrayList<Notice>();
        bases.forEach((pos, here) -> here.leases.values().forEach(let -> {
            if (let.ended || let.lease.until() == 0 || now < let.lease.until()) return;
            let.ended = true;
            due.add(new Notice(pos, let.lease.carrier(), "ended"));
        }));
        deadlines();
        for (var notice : due) {
            changed = true;
            if (stats != null) {
                stats.alert(new LinkStats.Key(LinkStats.Kind.LEASE, notice.base().toString(), notice.carrier()),
                        LinkStats.AlertKind.EXPIRED);
            }
            tell(notice.base(), notice.carrier(), notice.state());
        }
    }

    /** When the next pass or lease ends (wall clock), or {@link Long#MAX_VALUE}. */
    public long nextDeadline() {
        sweep();
        return deadline;
    }

    /** True once after who may associate changed, so that interfaces must choose their base again. */
    public boolean takeChanged() {
        sweep();
        boolean out = changed;
        changed = false;
        return out;
    }

    /** Whether the base has a mode other than by key, or a lease. */
    public boolean configured(NodePos base) {
        var here = bases.get(base);
        return here != null && (here.mode != Mode.KEY || !here.leases.isEmpty() || here.receipts.holds(RECEIPTS));
    }

    private static Tree leaseTree(Lease l) {
        return new Tree().put("carrier", l.carrier()).put("rate", l.rate()).put("allowance", l.allowance())
                .put("until", l.until()).put("suspended", l.suspended() ? 1L : 0L)
                .put("announce", l.announce() ? 1L : 0L).put("up", l.up()).put("down", l.down())
                .put("revision", l.revision());
    }

    private static Lease leaseOf(Tree l) {
        return new Lease(l.getString("carrier"), l.getLong("rate"), l.getLong("allowance"), l.getLong("until"),
                l.getLong("suspended") != 0, l.getLong("announce") != 0, l.getLong("up"), l.getLong("down"),
                l.getLong("revision"));
    }

    private static Tree baseTree(Base here) {
        var leases = new ArrayList<Tree>();
        for (var let : here.leases.values()) leases.add(leaseTree(let.lease));
        return new Tree().put("mode", here.mode.name()).put("leases", leases).put("revision", here.revision)
                .put("receipts", here.receipts.save(RECEIPTS));
    }

    private static Base baseOf(Tree entry, long now) {
        var here = new Base();
        here.mode = Mode.valueOf(entry.getString("mode"));
        here.revision = entry.getLong("revision");
        for (var l : entry.getTrees("leases")) {
            var let = new Let(leaseOf(l));
            let.ended = let.lease.until() != 0 && now >= let.lease.until();
            here.leases.put(let.lease.carrier(), let);
        }
        here.receipts.load(RECEIPTS, entry.getTree("receipts"));
        return here;
    }

    /** One base's mode, leases and receipts, for a base which is taken along. Its subscribers are only live. */
    public Tree save(NodePos base) {
        var here = bases.get(base);
        return baseTree(here == null ? new Base() : here);
    }

    /** Puts back at {@code base}, its position now, what {@link #save(NodePos)} gave. */
    public void load(NodePos base, Tree tree) {
        var here = baseOf(tree, clock.getAsLong());
        if (here.mode != Mode.KEY || !here.leases.isEmpty() || here.receipts.holds(RECEIPTS)) bases.put(base, here);
        changed = true;
        deadlines();
    }

    /** Modes, leases and receipts; admissions are not saved. */
    public Tree save() {
        var list = new ArrayList<Tree>();
        bases.forEach((pos, here) -> list.add(baseTree(here).put("pos", pos.toString())));
        return new Tree().put("bases", list);
    }

    public void load(Tree tree) {
        bases.clear();
        admissions.clear();
        long now = clock.getAsLong();
        if (tree.has("bases")) {
            for (var entry : tree.getTrees("bases")) {
                var here = baseOf(entry, now);
                bases.put(NodePos.parse(entry.getString("pos")), here);
            }
        }
        deadlines();
    }
}
