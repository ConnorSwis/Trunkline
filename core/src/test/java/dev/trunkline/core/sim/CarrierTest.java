package dev.trunkline.core.sim;

import static dev.trunkline.core.sim.Sim.address;
import static dev.trunkline.core.sim.Sim.at;
import static dev.trunkline.core.sim.Sim.expectCode;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.trunkline.core.service.CustomerBook;
import dev.trunkline.core.router.Router;
import dev.trunkline.core.addr.Cidr;
import dev.trunkline.core.addr.DeviceId;
import dev.trunkline.core.addr.Ip4;
import dev.trunkline.core.engine.BackboneBudget;
import dev.trunkline.core.engine.BaseAccess;
import dev.trunkline.core.engine.DropReason;
import dev.trunkline.core.engine.LinkStats;
import dev.trunkline.core.graph.NodePos;
import dev.trunkline.core.service.AccessRules;
import dev.trunkline.core.router.OpLog;
import dev.trunkline.core.router.Preferences;
import dev.trunkline.core.router.Suggestions;
import dev.trunkline.core.router.Transit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Agreements, preferences, leases, budgets and counters: the carrier's classes by themselves. */
class CarrierTest {
    private static final long NOON = 1_700_000_000_000L;
    private static final DeviceId SELLER = new DeviceId(1);
    private static final DeviceId BUYER = new DeviceId(2);
    private static final NodePos MAST = new NodePos("minecraft:overworld", 1, 64, 1);

    private long time = NOON;

    private static Transit.Terms terms(long rate, long allowance, long until) {
        return new Transit.Terms("", rate, allowance, until, List.of());
    }

    @Test
    void anOperationIsAppliedOnceAndAYoungLogIsNeverShortened() {
        var log = new OpLog();
        for (int i = 0; i < OpLog.PER_SCOPE; i++) log.record("r", "op" + i, "plan:a", NOON);
        expectCode("limit", () -> log.record("r", "more", "plan:a", NOON + OpLog.KEEP_MILLIS - 1));
        log.record("r", "more", "plan:a", NOON + OpLog.KEEP_MILLIS);
        assertNull(log.find("r", "op0"));
        assertEquals("plan:a", log.find("r", "op1").subject());
        expectCode("invalid", () -> OpLog.check("two words"));
        var again = new OpLog();
        again.load(log.save());
        assertEquals("plan:a", again.find("r", "more").subject());
    }

    @Test
    void preferencesAndSuggestionsKeepOnlyWhatSaysSomething() {
        var preferences = new Preferences();
        preferences.set(BUYER, 5, false);
        assertEquals(5, preferences.cost(BUYER));
        preferences.set(BUYER, 0, false);
        assertTrue(preferences.peers().isEmpty());
        expectCode("invalid", () -> preferences.set(BUYER, Preferences.MAX_COST + 1, false));
        for (int i = 0; i < Preferences.MAX_PEERS; i++) preferences.set(new DeviceId(10 + i), 1, false);
        expectCode("limit", () -> preferences.set(BUYER, 1, false));

        var suggestions = new Suggestions();
        suggestions.set(SELLER, new Suggestions.Suggestion("start.isp.craft", "", ""));
        var again = new Suggestions();
        again.load(suggestions.save());
        assertEquals("start.isp.craft", again.of(SELLER).home());
        expectCode("invalid", () -> suggestions.set(SELLER, new Suggestions.Suggestion("not a host", "", "")));
        suggestions.set(SELLER, Suggestions.Suggestion.NONE);
        assertEquals(Suggestions.Suggestion.NONE, suggestions.of(SELLER));
    }

    @Test
    void anAgreementPaysForBothDirectionsAndEnds() {
        var sim = new Sim();
        sim.twoRouters();
        var router = sim.engine.router(at(0, 0, 0));
        var self = router.deviceId();
        var far = Ip4.parse("198.51.100.7");
        var transit = new Transit();
        var stats = new LinkStats(() -> time);
        transit.attach(stats, () -> time);
        var states = new ArrayList<String>();
        transit.observe(n -> states.add(n.state()));

        // An open router carries anyone, as before; a closed one wants an agreement.
        assertTrue(transit.admit(router, BUYER, far, 100, true, time));
        router.setRules(new AccessRules(false, "", List.of(Cidr.parse("203.0.113.0/24"))));
        assertFalse(transit.admit(router, BUYER, far, 100, true, time));
        assertTrue(transit.admit(router, BUYER, Ip4.parse("203.0.113.9"), 100, true, time), "free addresses");
        assertTrue(transit.admit(router, BUYER, Ip4.REGISTRY, 100, true, time));

        transit.offer(self, BUYER, terms(0, 250, time + 60_000));
        assertFalse(transit.admit(router, BUYER, far, 100, true, time), "not accepted yet");
        transit.accept(BUYER, self, true);
        assertTrue(transit.admit(router, BUYER, far, 100, true, time));
        transit.charged(router, BUYER, far, 100, true, time);
        transit.charged(router, BUYER, far, 100, false, time);
        transit.charged(router, BUYER, Ip4.REGISTRY, 100, true, time);
        var agreement = transit.sold(self).getFirst();
        assertEquals(100, agreement.up());
        assertEquals(100, agreement.down());
        assertEquals(50, agreement.terms().bytes(), "one allowance for both");
        transit.charged(router, BUYER, far, 100, true, time);
        assertEquals(Transit.State.EXHAUSTED, transit.sold(self).getFirst().state());
        assertFalse(transit.admit(router, BUYER, far, 100, true, time));

        transit.offer(self, BUYER, terms(0, 500, time + 60_000));
        assertTrue(transit.usable(self, BUYER, time));
        assertTrue(transit.takeRoutesChanged());
        assertFalse(transit.takeRoutesChanged());
        time += 60_000;
        assertTrue(transit.takeRoutesChanged(), "its time ran out");
        assertEquals(Long.MAX_VALUE, transit.nextDeadline());
        assertEquals("expired", states.getLast());

        var again = new Transit();
        again.attach(stats, () -> time);
        again.load(transit.save());
        assertEquals(transit.sold(self), again.sold(self));
        assertEquals(transit.bought(BUYER), again.bought(BUYER));
        again.forget(BUYER);
        assertTrue(again.sold(self).isEmpty());
    }

    @Test
    void aSaleToANeighbourFollowsTheRulesOfARecord() {
        var sim = new Sim();
        sim.twoRouters();
        sim.engine.setWallClock(() -> time);
        var router = sim.engine.router(at(0, 0, 0));
        var add = new Router.Sale("wholesale", 5000L, null, null, null, 1000, 60);
        var first = router.sell(BUYER, add, new CustomerBook.Options("order-1", -1));
        assertEquals(1000, first.agreement().terms().bytes(), "adding to no limit sets one");
        assertEquals(time + 60_000, first.agreement().terms().ends());
        time += 1000;
        var again = router.sell(BUYER, add, new CustomerBook.Options("order-1", -1));
        assertTrue(again.repeated());
        assertEquals(first.agreement(), again.agreement());
        var second = router.sell(BUYER, add, new CustomerBook.Options("order-2", -1)).agreement();
        assertEquals(2000, second.terms().bytes(), "added once for each request");
        assertEquals(first.agreement().terms().ends() + 60_000, second.terms().ends());
        expectCode("conflict", () -> router.sell(new DeviceId(3), add, new CustomerBook.Options("order-1", -1)));
        expectCode("invalid", () -> router.sell(BUYER, add, CustomerBook.Options.NONE));
        expectCode("invalid", () -> router.sell(BUYER, new Router.Sale(null, 5L, null, null, null, 0, 0),
                CustomerBook.Options.NONE));
        assertEquals(second.terms(), sim.engine.transit().sold(router.deviceId()).getFirst().terms());
        var changed = router.sell(BUYER, new Router.Sale(null, 0L, null, null, null, 0, 0), CustomerBook.Options.NONE);
        assertEquals(2000, changed.agreement().terms().bytes(), "only what was named changes");
        assertEquals("wholesale", changed.agreement().terms().name());
    }

    @Test
    void agreementsAreBoundedAndSuspensionRefuses() {
        var transit = new Transit();
        transit.maxPerRouter(1);
        transit.offer(SELLER, BUYER, terms(0, -1, 0));
        expectCode("limit", () -> transit.offer(SELLER, new DeviceId(3), terms(0, -1, 0)));
        expectCode("invalid", () -> transit.offer(SELLER, SELLER, terms(0, -1, 0)));
        expectCode("not_found", () -> transit.accept(new DeviceId(3), SELLER, true));
        transit.accept(BUYER, SELLER, true);
        transit.offer(new DeviceId(3), BUYER, terms(0, -1, 0));
        expectCode("limit", () -> transit.accept(BUYER, new DeviceId(3), true));
        transit.suspend(SELLER, BUYER, true);
        assertFalse(transit.usable(SELLER, BUYER, time));
        transit.remove(SELLER, BUYER);
        assertTrue(transit.sold(SELLER).isEmpty());
    }

    @Test
    void aMastLeasedToCarriersAdmitsTheirSubscribersUntilPassOrLeaseEnds() {
        var access = new BaseAccess(pos -> "own.craft");
        var stats = new LinkStats(() -> time);
        access.attach(stats, () -> time);
        var sim = new UUID(1, 1);
        assertTrue(access.admits(5, "wlan0", MAST, time), "access by key admits as before");
        access.setMode(MAST, BaseAccess.Mode.CARRIERS);
        assertEquals("carrier_denied", access.refusal(5, "wlan0", MAST, time));
        access.setSubscriber(5, "wlan0", sim, "tel.craft", "1000", time + 10_000);
        assertEquals("carrier_denied", access.refusal(5, "wlan0", MAST, time), "no lease for that carrier");
        access.setLease(MAST, "tel.craft", 0, 100, 0, true);
        assertTrue(access.admits(5, "wlan0", MAST, time));
        assertEquals(List.of("tel.craft"), access.announced(MAST));

        access.charged(5, "wlan0", MAST, 100, true, time);
        assertEquals("restricted", access.refusal(5, "wlan0", MAST, time));
        assertEquals(100, access.leases(MAST).getFirst().up());
        assertEquals(100, access.subscribers(MAST).getFirst().up());
        var add = new BaseAccess.Change(null, null, null, null, null, 50, 0);
        var once = new CustomerBook.Options("a", -1);
        var added = access.change(MAST, "tel.craft", add, once, time);
        assertFalse(added.repeated());
        assertEquals(50, added.lease().allowance());
        assertTrue(access.change(MAST, "tel.craft", add, once, time).repeated(), "added once");
        assertEquals(50, access.leases(MAST).getFirst().allowance());
        expectCode("conflict", () -> access.change(MAST, "tel.craft",
                new BaseAccess.Change(null, null, null, null, null, 60, 0), once, time));
        expectCode("invalid", () -> access.change(MAST, "tel.craft", add, CustomerBook.Options.NONE, time));
        expectCode("stale_revision", () -> access.change(MAST, "tel.craft", add,
                new CustomerBook.Options("b", added.lease().revision() - 1), time));
        access.suspendLease(MAST, "tel.craft", true);
        assertEquals("suspended", access.refusal(5, "wlan0", MAST, time));
        access.suspendLease(MAST, "tel.craft", false);

        access.takeChanged();
        time += 10_000;
        assertTrue(access.takeChanged(), "the pass ran out");
        assertFalse(access.admits(5, "wlan0", MAST, time));

        var again = new BaseAccess(pos -> "");
        again.attach(stats, () -> time);
        again.load(access.save());
        assertEquals(BaseAccess.Mode.CARRIERS, again.mode(MAST));
        assertEquals(access.leases(MAST), again.leases(MAST));
        var kept = again.change(MAST, "tel.craft", new BaseAccess.Change(null, null, null, null, null, 50, 0),
                new CustomerBook.Options("a", -1), time);
        assertTrue(kept.repeated(), "a receipt is saved");
        assertTrue(again.subscribers(MAST).isEmpty(), "who was there is not saved");
    }

    @Test
    void oneSimIsAdmittedOnOneInterfaceAndLeasesAreBounded() {
        var access = new BaseAccess(pos -> "tel.craft");
        access.setMode(MAST, BaseAccess.Mode.CARRIERS);
        var sim = new UUID(1, 2);
        access.setSubscriber(5, "wlan0", sim, "tel.craft", "1000", Long.MAX_VALUE);
        assertTrue(access.admits(5, "wlan0", MAST, NOON), "the mast's own carrier needs no lease");
        access.setSubscriber(6, "wlan0", sim, "tel.craft", "1000", Long.MAX_VALUE);
        assertFalse(access.admits(5, "wlan0", MAST, NOON));
        access.maxLeases(1);
        access.setLease(MAST, "a.craft", 0, -1, 0, false);
        expectCode("limit", () -> access.setLease(MAST, "b.craft", 0, -1, 0, false));
        expectCode("invalid", () -> access.setLease(MAST, "not a domain", 0, -1, 0, false));
        access.forget(MAST);
        assertTrue(access.leases(MAST).isEmpty());
    }

    @Test
    void theLimitedBackboneLinksOnlyDimensionsAndKeepsToItsBudget() {
        var budget = new BackboneBudget();
        var here = new NodePos("minecraft:overworld", 0, 0, 0);
        var there = new NodePos("minecraft:the_nether", 0, 0, 0);
        assertEquals(BackboneBudget.Mode.UNLIMITED, budget.mode());
        assertTrue(budget.allows(here, here));
        budget.mode(BackboneBudget.Mode.LIMITED);
        budget.limits(100, 150);
        assertFalse(budget.allows(here, new NodePos("minecraft:overworld", 9000, 0, 0)));
        assertTrue(budget.allows(here, there));
        var pair = BackboneBudget.dimPair(here.dim(), there.dim());
        assertEquals(pair, BackboneBudget.dimPair(there.dim(), here.dim()));
        assertTrue(budget.take("a", pair, 80, 1));
        assertFalse(budget.take("a", pair, 80, 1), "the owner's budget");
        assertTrue(budget.take("b", pair, 70, 1));
        assertFalse(budget.take("c", pair, 1, 1), "the world's budget");
        assertTrue(budget.take("a", pair, 500, 2), "one large packet in an idle tick");
        budget.mode(BackboneBudget.Mode.OFF);
        assertFalse(budget.take("a", pair, 1, 3));
        assertFalse(budget.allows(here, there));
    }

    @Test
    void countersKeepAnHourAndAlertOnce() {
        var stats = new LinkStats(() -> time);
        var alerts = new ArrayList<LinkStats.AlertKind>();
        stats.observe(a -> alerts.add(a.kind()));
        var key = new LinkStats.Key(LinkStats.Kind.PORT, "r", "0");
        stats.state(key, true);
        assertTrue(alerts.isEmpty());
        stats.state(key, false);
        stats.state(key, false);
        stats.traffic(key, 10, 20);
        for (int i = 0; i < 40; i++) stats.drop(key, DropReason.QUEUE_FULL);
        assertEquals(List.of(LinkStats.AlertKind.DOWN, LinkStats.AlertKind.CONGESTED), alerts);
        var minute = stats.minutes(key, 60).getFirst();
        assertEquals(10, minute.up());
        assertEquals(20, minute.down());
        assertEquals(40, minute.queueDrops());
        time += 3 * 60_000;
        stats.traffic(key, 1, 1);
        assertEquals(LinkStats.AlertKind.CLEAR, alerts.getLast());
        time += 61 * 60_000;
        assertTrue(stats.minutes(key, 60).isEmpty());

        stats.maxSubjects(1);
        stats.traffic(new LinkStats.Key(LinkStats.Kind.PORT, "r", "1"), 1, 1);
        assertEquals(0, stats.since(key), "the quietest makes room");
    }
}
