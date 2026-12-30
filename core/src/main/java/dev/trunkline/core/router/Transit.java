package dev.trunkline.core.router;

import dev.trunkline.core.addr.Cidr;
import dev.trunkline.core.addr.DeviceId;
import dev.trunkline.core.addr.Ip4;
import dev.trunkline.core.engine.LinkStats;
import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.persist.Tree;
import dev.trunkline.core.service.CustomerBook;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/**
 * Agreements by which one router carries another's traffic: the seller offers terms, the buyer accepts, and one
 * shared allowance and rate pays for both directions. A router is named by the device id of the previous hop,
 * which the engine knows itself. Called under the engine lock.
 *
 * <p>Who needs an agreement: a router whose policy is {@link Policy#AGREEMENTS} (or DEFAULT with a closed default
 * rules) carries another router's packets only if it sells to that router, buys from it, or delivers them to a
 * device on one of its own networks (where the device's record decides, as before). Free addresses always pass and
 * are never charged.
 *
 * <p>For {@link #admit} and {@link #charged}: {@code up} true means {@code neighbour} is the router the packet
 * came from and {@code dst} its destination; {@code up} false means {@code neighbour} is the router it goes to
 * next and {@code dst} the far end as that router sees it (the packet's source).
 *
 * <p>Owner: carrier (internet contract section 7).
 */
public final class Transit {
    public static final int MAX_ROUTES = 16;
    private static final long MIN_BURST = 9_000;
    private static final int LOCAL_CACHE = 256;
    private static final long LOCAL_MILLIS = 1_000;

    /** Which traffic of other routers one carries. DEFAULT follows the access rules: closed means AGREEMENTS. */
    public enum Policy {
        DEFAULT, OPEN, AGREEMENTS
    }

    public enum State {
        OFFERED, ACTIVE, EXHAUSTED, EXPIRED, SUSPENDED
    }

    /**
     * The fields of a record: {@code rate} in bytes a second (0 none) for both directions together, {@code bytes} left
     * (-1 none), {@code ends} in UTC epoch milliseconds (0 never), {@code routes} the destinations the buyer may reach
     * (empty: all).
     */
    public record Terms(String name, long rate, long bytes, long ends, List<Cidr> routes) {
    }

    /** An agreement as a sale left it; {@code repeated} when the request had been applied before. */
    public record Sold(Agreement agreement, String requestId, boolean repeated) {
    }

    /** {@code up} is what came from the buyer, {@code down} what was sent towards it. */
    public record Agreement(DeviceId seller, DeviceId buyer, Terms terms, boolean accepted, State state, long up,
            long down) {
    }

    /** Something changed: {@code state} is a {@link State} name in lower case, or "removed". */
    public record Notice(DeviceId seller, DeviceId buyer, String state) {
    }

    private static final class Sale {
        Terms terms;
        boolean accepted;
        boolean suspended;
        long up;
        long down;
        double tokens;
        long filled;
        /** The end by time has been told. */
        boolean ended;

        Sale(Terms terms) {
            this.terms = terms;
        }

        State state(long now) {
            if (suspended) return State.SUSPENDED;
            if (terms.ends() != 0 && now >= terms.ends()) return State.EXPIRED;
            if (terms.bytes() == 0) return State.EXHAUSTED;
            return accepted ? State.ACTIVE : State.OFFERED;
        }
    }

    private record Local(DeviceId via, Ip4 dst) {
    }

    private record Seen(boolean local, long at) {
    }

    private final Map<DeviceId, Map<DeviceId, Sale>> sales = new TreeMap<>();
    private final Map<DeviceId, Policy> policies = new TreeMap<>();
    private final Map<Local, Seen> locals = new LinkedHashMap<>();
    private final List<Consumer<Notice>> observers = new ArrayList<>();
    private int max = 32;
    private LinkStats stats;
    private LongSupplier clock = System::currentTimeMillis;
    private long deadline = Long.MAX_VALUE;
    private boolean changed;

    /** Where traffic is counted and alerts are raised, and the wall clock ends are measured against. */
    public void attach(LinkStats linkStats, LongSupplier wallClock) {
        stats = linkStats;
        clock = wallClock;
    }

    /** Something outside the agreements changed which neighbours may be routed to, such as a preference. */
    public void routesChanged() {
        changed = true;
    }

    /** {@code network.transitMax}: sold, and accepted, per router. */
    public void maxPerRouter(int agreements) {
        max = Math.max(0, agreements);
    }

    /** Told of every change, under the engine lock: it may only queue something. Closing the result stops it. */
    public AutoCloseable observe(Consumer<Notice> observer) {
        observers.add(observer);
        return () -> observers.remove(observer);
    }

    private Sale sale(DeviceId seller, DeviceId buyer) {
        var of = sales.get(seller);
        return of == null ? null : of.get(buyer);
    }

    private static boolean free(Router via, Ip4 address) {
        if (address.equals(Ip4.REGISTRY)) return true;
        for (var range : via.rules().free()) {
            if (range.contains(address)) return true;
        }
        return false;
    }

    private boolean agreementsRequired(Router via, DeviceId id) {
        return switch (policy(id)) {
            case AGREEMENTS -> true;
            case OPEN -> false;
            case DEFAULT -> !via.rules().open();
        };
    }

    /** Whether the address is of a device on one of the router's own networks; remembered for a second. */
    private boolean local(Router via, DeviceId id, Ip4 dst, long now) {
        var key = new Local(id, dst);
        var seen = locals.get(key);
        if (seen != null && now - seen.at() < LOCAL_MILLIS && now >= seen.at()) return seen.local();
        boolean local = via.deviceAt(dst) != null;
        locals.remove(key);
        locals.put(key, new Seen(local, now));
        if (locals.size() > LOCAL_CACHE) {
            var oldest = locals.keySet().iterator();
            oldest.next();
            oldest.remove();
        }
        return local;
    }

    /**
     * Whether {@code via} may carry this packet for {@code previousHop}. {@code now} is the wall clock. A refusal
     * is not charged.
     */
    public boolean admit(Router via, DeviceId previousHop, Ip4 dst, int bytes, boolean up, long now) {
        if (previousHop == null || free(via, dst)) return true;
        var id = via.deviceId();
        var sale = sale(id, previousHop);
        if (sale != null && (sale.accepted || sale.suspended)) {
            var state = sale.state(now);
            if (state == State.ACTIVE && (!up || routed(sale, dst))) return room(sale, bytes, now);
            // What is delivered here follows the device records, whatever became of the agreement.
            return up && local(via, id, dst, now);
        }
        if (!up || !agreementsRequired(via, id)) return true;
        var bought = sale(previousHop, id);
        return bought != null && bought.accepted || local(via, id, dst, now);
    }

    private static boolean routed(Sale sale, Ip4 dst) {
        return sale.terms.routes().isEmpty() || sale.terms.routes().stream().anyMatch(r -> r.contains(dst));
    }

    private static boolean room(Sale sale, int bytes, long now) {
        long rate = sale.terms.rate();
        if (rate == 0) return true;
        long burst = Math.max(MIN_BURST, rate * 2);
        if (sale.filled == 0) sale.tokens = burst;
        else if (now > sale.filled) sale.tokens = Math.min(burst, sale.tokens + (now - sale.filled) * (double) rate / 1000);
        sale.filled = now;
        return sale.tokens >= Math.min(bytes, burst);
    }

    /** Charges a packet that was really transmitted. */
    public void charged(Router via, DeviceId previousHop, Ip4 dst, int bytes, boolean up, long now) {
        if (previousHop == null) return;
        var id = via.deviceId();
        var sale = sale(id, previousHop);
        if (sale == null || !sale.accepted || free(via, dst)) return;
        // What is delivered here although the agreement does not cover it was never the agreement's.
        if (sale.state(now) != State.ACTIVE || up && !routed(sale, dst)) return;
        if (up) sale.up += bytes;
        else sale.down += bytes;
        if (sale.terms.rate() > 0) sale.tokens -= bytes;
        var key = new LinkStats.Key(LinkStats.Kind.TRANSIT, id.toString(), previousHop.toString());
        if (stats != null) stats.traffic(key, up ? bytes : 0, up ? 0 : bytes);
        var terms = sale.terms;
        if (terms.bytes() <= 0) return;
        long left = Math.max(0, terms.bytes() - bytes);
        sale.terms = new Terms(terms.name(), terms.rate(), left, terms.ends(), terms.routes());
        if (left == 0) {
            changed = true;
            if (stats != null) stats.alert(key, LinkStats.AlertKind.EXHAUSTED);
            tell(id, previousHop, "exhausted");
        }
    }

    /** Whether {@code seller} would carry {@code buyer} under an agreement now (for the choice of routes). */
    public boolean usable(DeviceId seller, DeviceId buyer, long now) {
        var sale = sale(seller, buyer);
        return sale != null && sale.state(now) == State.ACTIVE;
    }

    public Policy policy(DeviceId router) {
        return policies.getOrDefault(router, Policy.DEFAULT);
    }

    public void setPolicy(DeviceId router, Policy policy) {
        if (policy == Policy.DEFAULT) policies.remove(router);
        else policies.put(router, policy);
        changed = true;
    }

    public static Terms checked(Terms terms) {
        var name = RouterState.checkName(terms.name());
        CustomerBook.checkLimits(terms.rate(), terms.bytes(), terms.ends());
        if (terms.routes().size() > MAX_ROUTES) throw new NetException("limit", "at most " + MAX_ROUTES + " destinations");
        return new Terms(name, terms.rate(), terms.bytes(), terms.ends(),
                terms.routes().stream().map(Cidr::canonical).distinct().toList());
    }

    /** Offers, or changes the terms of, an agreement; an accepted one stays accepted and keeps its counters. */
    public void offer(DeviceId seller, DeviceId buyer, Terms terms) {
        if (seller.equals(buyer)) throw new NetException("invalid", "a router cannot sell to itself");
        var clean = checked(terms);
        var old = sale(seller, buyer);
        if (old == null) {
            var of = sales.get(seller);
            if ((of == null ? 0 : of.size()) >= max) {
                throw new NetException("limit", "at most " + max + " transit customers");
            }
            old = new Sale(clean);
            sales.computeIfAbsent(seller, key -> new TreeMap<>()).put(buyer, old);
        }
        old.terms = clean;
        old.filled = 0;
        old.ended = false;
        updated(seller, buyer, old);
    }

    private Sale require(DeviceId seller, DeviceId buyer) {
        var sale = sale(seller, buyer);
        if (sale == null) throw new NetException("not_found", "no such agreement");
        return sale;
    }

    public void accept(DeviceId buyer, DeviceId seller, boolean accept) {
        var sale = require(seller, buyer);
        if (accept && !sale.accepted && bought(buyer).stream().filter(Agreement::accepted).count() >= max) {
            throw new NetException("limit", "at most " + max + " transit suppliers");
        }
        sale.accepted = accept;
        updated(seller, buyer, sale);
    }

    public void suspend(DeviceId seller, DeviceId buyer, boolean suspended) {
        var sale = require(seller, buyer);
        sale.suspended = suspended;
        updated(seller, buyer, sale);
    }

    private void updated(DeviceId seller, DeviceId buyer, Sale sale) {
        changed = true;
        deadlines();
        tell(seller, buyer, sale.state(clock.getAsLong()).name().toLowerCase(java.util.Locale.ROOT));
    }

    public void remove(DeviceId seller, DeviceId buyer) {
        require(seller, buyer);
        var of = sales.get(seller);
        of.remove(buyer);
        if (of.isEmpty()) sales.remove(seller);
        changed = true;
        deadlines();
        tell(seller, buyer, "removed");
    }

    private void tell(DeviceId seller, DeviceId buyer, String state) {
        var notice = new Notice(seller, buyer, state);
        for (var observer : List.copyOf(observers)) observer.accept(notice);
    }

    private Agreement view(DeviceId seller, DeviceId buyer, Sale sale) {
        return new Agreement(seller, buyer, sale.terms, sale.accepted, sale.state(clock.getAsLong()), sale.up,
                sale.down);
    }

    public List<Agreement> sold(DeviceId seller) {
        var out = new ArrayList<Agreement>();
        sales.getOrDefault(seller, Map.of()).forEach((buyer, sale) -> out.add(view(seller, buyer, sale)));
        return out;
    }

    public List<Agreement> bought(DeviceId buyer) {
        var out = new ArrayList<Agreement>();
        sales.forEach((seller, of) -> {
            var sale = of.get(buyer);
            if (sale != null) out.add(view(seller, buyer, sale));
        });
        return out;
    }

    /** The router's block was removed or changed its owner: its agreements are gone. */
    public void forget(DeviceId router) {
        for (var agreement : sold(router)) remove(router, agreement.buyer());
        for (var agreement : bought(router)) remove(agreement.seller(), router);
        policies.remove(router);
        changed = true;
    }

    private void deadlines() {
        long next = Long.MAX_VALUE;
        for (var of : sales.values()) {
            for (var sale : of.values()) {
                if (sale.terms.ends() != 0 && !sale.ended) next = Math.min(next, sale.terms.ends());
            }
        }
        deadline = next;
    }

    /** Tells of agreements whose time has run out. Cheap until one is due. */
    private void sweep() {
        long now = clock.getAsLong();
        if (now < deadline) return;
        var due = new ArrayList<Notice>();
        sales.forEach((seller, of) -> of.forEach((buyer, sale) -> {
            if (sale.ended || sale.terms.ends() == 0 || now < sale.terms.ends()) return;
            sale.ended = true;
            due.add(new Notice(seller, buyer, "expired"));
        }));
        deadlines();
        for (var notice : due) {
            changed = true;
            if (stats != null) {
                stats.alert(new LinkStats.Key(LinkStats.Kind.TRANSIT, notice.seller().toString(),
                        notice.buyer().toString()), LinkStats.AlertKind.EXPIRED);
            }
            tell(notice.seller(), notice.buyer(), notice.state());
        }
    }

    /** When the next agreement ends (wall clock), or {@link Long#MAX_VALUE}. */
    public long nextDeadline() {
        sweep();
        return deadline;
    }

    /** True once after an agreement changed state, so that routes must be chosen again. */
    public boolean takeRoutesChanged() {
        sweep();
        boolean out = changed;
        changed = false;
        return out;
    }

    private static Tree saleTree(DeviceId seller, DeviceId buyer, Sale sale) {
        return new Tree()
                .put("seller", seller.toString()).put("buyer", buyer.toString()).put("name", sale.terms.name())
                .put("rate", sale.terms.rate()).put("bytes", sale.terms.bytes())
                .put("ends", sale.terms.ends())
                .put("routes", sale.terms.routes().stream().map(Cidr::toString).toList())
                .put("accepted", sale.accepted ? 1L : 0L).put("suspended", sale.suspended ? 1L : 0L)
                .put("up", sale.up).put("down", sale.down);
    }

    private static Sale saleOf(Tree entry, long now) {
        var sale = new Sale(new Terms(entry.getString("name"), entry.getLong("rate"),
                entry.getLong("bytes"), entry.getLong("ends"),
                entry.getStrings("routes").stream().map(Cidr::parse).toList()));
        sale.accepted = entry.getLong("accepted") != 0;
        sale.suspended = entry.getLong("suspended") != 0;
        sale.up = entry.getLong("up");
        sale.down = entry.getLong("down");
        sale.ended = sale.terms.ends() != 0 && now >= sale.terms.ends();
        return sale;
    }

    /** Whether the router chose a policy, sells to anybody, or accepted an offer. An offer to it alone is not. */
    public boolean concerns(DeviceId router) {
        return policies.containsKey(router) || sales.containsKey(router)
                || bought(router).stream().anyMatch(Agreement::accepted);
    }

    /** Everything about one router, which is taken along: what it sells, what it buys, its policy and op ids. */
    public Tree save(DeviceId router) {
        var list = new ArrayList<Tree>();
        sales.forEach((seller, of) -> of.forEach((buyer, sale) -> {
            if (seller.equals(router) || buyer.equals(router)) list.add(saleTree(seller, buyer, sale));
        }));
        return new Tree().put("policy", policy(router).name()).put("agreements", list);
    }

    /**
     * Puts back what {@link #save(DeviceId)} gave, when the router is now {@code router} and was {@code was}. An
     * agreement which the other side has meanwhile is kept as it is. No limit is applied: it was paid for.
     */
    public void load(DeviceId router, DeviceId was, Tree tree) {
        var chosen = Policy.valueOf(tree.getString("policy"));
        if (chosen != Policy.DEFAULT) policies.put(router, chosen);
        long now = clock.getAsLong();
        for (var entry : tree.getTrees("agreements")) {
            var seller = DeviceId.parse(entry.getString("seller"));
            var buyer = DeviceId.parse(entry.getString("buyer"));
            if (seller.equals(was)) seller = router;
            if (buyer.equals(was)) buyer = router;
            if (seller.equals(buyer)) continue;
            sales.computeIfAbsent(seller, key -> new TreeMap<>()).putIfAbsent(buyer, saleOf(entry, now));
        }
        changed = true;
        deadlines();
    }

    public Tree save() {
        var policyList = new ArrayList<Tree>();
        policies.forEach((id, policy) -> policyList.add(new Tree().put("id", id.toString()).put("policy", policy.name())));
        var list = new ArrayList<Tree>();
        sales.forEach((seller, of) -> of.forEach((buyer, sale) -> list.add(saleTree(seller, buyer, sale))));
        return new Tree().put("policies", policyList).put("agreements", list);
    }

    public void load(Tree tree) {
        sales.clear();
        policies.clear();
        locals.clear();
        if (tree.has("policies")) {
            for (var entry : tree.getTrees("policies")) {
                policies.put(DeviceId.parse(entry.getString("id")), Policy.valueOf(entry.getString("policy")));
            }
        }
        long now = clock.getAsLong();
        if (tree.has("agreements")) {
            for (var entry : tree.getTrees("agreements")) {
                var sale = saleOf(entry, now);
                sales.computeIfAbsent(DeviceId.parse(entry.getString("seller")), key -> new TreeMap<>())
                        .put(DeviceId.parse(entry.getString("buyer")), sale);
            }
        }
        deadlines();
    }
}
