package dev.trunkline.core.sim;

import static dev.trunkline.core.sim.Sim.address;
import static dev.trunkline.core.sim.Sim.at;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.trunkline.core.addr.Cidr;
import dev.trunkline.core.addr.Ip4;
import dev.trunkline.core.engine.NetEngine;
import dev.trunkline.core.engine.NetLimits;
import dev.trunkline.core.firewall.Rule;
import dev.trunkline.core.graph.NodeKind;
import dev.trunkline.core.persist.PersistException;
import dev.trunkline.core.persist.Tree;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class PersistenceTest {
    /** Deep copy through the public view, as an NBT mapping would do. */
    static Tree copy(Tree tree) {
        var out = new Tree();
        tree.asMap().forEach((key, value) -> out.put(key, copyValue(value)));
        return out;
    }

    private static Object copyValue(Object value) {
        return switch (value) {
            case Tree t -> copy(t);
            case byte[] b -> b.clone();
            case List<?> list -> list.stream().map(PersistenceTest::copyValue).toList();
            default -> value;
        };
    }

    static String describe(Object value) {
        return switch (value) {
            case Tree t -> t.asMap().entrySet().stream().map(e -> e.getKey() + "=" + describe(e.getValue())).toList().toString();
            case byte[] b -> java.util.Arrays.toString(b);
            case List<?> list -> list.stream().map(PersistenceTest::describe).toList().toString();
            default -> value.toString();
        };
    }

    @Test
    void everythingSurvivesASaveAndLoad() {
        var sim = new Sim();
        var hosts = sim.twoRouters();
        sim.device(NodeKind.REGISTRY, -1, 1, 0);
        sim.tick(5);
        var router = sim.engine.router(at(0, 0, 0));
        router.addRoute(Cidr.parse("172.16.0.0/16"), Ip4.parse("10.9.9.9"), 3);
        router.setFirewall(List.of(new Rule(false, "stream", Cidr.parse("10.0.0.0/8"), null, 1, 10)));
        router.trust(sim.engine.router(at(10, 0, 0)).deviceId(), true);
        hosts[1].configureStatic("eth0", Cidr.parse(address(hosts[1]) + "/24"), hosts[1].interfaces().getFirst().gateway(),
                List.of(Ip4.parse("10.0.0.1")));
        sim.engine.setDevicePassword(at(0, 0, 0), "hunter2".getBytes());
        sim.engine.setProvision(1, "web", Map.of("domain", "a.craft", "n", 3));
        var addressA = address(hosts[0]);
        var addressB = address(hosts[1]);
        var saved = sim.engine.save();
        var leases = router.leases().stream().map(l -> l.lease()).toList();

        var next = new Sim();
        next.engine = NetEngine.load(new NetLimits(), 99, next::record, copy(saved));
        assertEquals(describe(saved), describe(next.engine.save()));
        var loaded = next.engine.router(at(0, 0, 0));
        assertEquals(router.deviceId(), loaded.deviceId());
        assertEquals(leases, loaded.leases().stream().map(l -> l.lease()).toList());
        assertEquals(1, loaded.firewall().size());
        assertTrue(loaded.routes().stream().anyMatch(r -> r.metric() == 3));

        next.engine.attachNic(1, "eth0", at(-2, 0, 0));
        next.engine.attachNic(2, "eth0", at(12, 0, 0));
        var a = next.engine.host(1);
        var b = next.engine.host(2);
        next.addressed(a, b);
        assertEquals(addressA, address(a));
        assertEquals(addressB, address(b));
        assertTrue(b.interfaces().getFirst().staticMode());
        assertEquals("ok", next.ping(a, addressB));
        assertEquals("ok", next.ping(a, Ip4.REGISTRY));
        assertEquals("web", a.provision().get("role"));
        assertTrue(next.engine.unlockDevice(1, at(0, 0, 0), "hunter2".getBytes()));
    }

    @Test
    void futureAndDamagedDataIsRefusedAndLeftAlone() {
        var sim = new Sim();
        sim.lan(1);
        var saved = sim.engine.save();
        var future = copy(saved).put("version", 2L); // 1 is current
        var before = describe(future);
        var error = assertThrows(PersistException.class,
                () -> NetEngine.load(new NetLimits(), 0, (h, n, a) -> {
                }, future));
        assertTrue(error.getMessage().contains("version 2"));
        assertEquals(before, describe(future));
        for (var damaged : List.of(new Tree(), copy(saved).put("nodes", "x"), copy(saved).put("version", "1"),
                copy(saved).put("routers", List.of(new Tree().put("pos", "nowhere"))))) {
            assertThrows(PersistException.class, () -> NetEngine.load(new NetLimits(), 0, (h, n, a) -> {
            }, damaged));
        }
    }

    @Test
    void devicePasswordsAreRateLimited() {
        var sim = new Sim();
        sim.lan(1);
        assertTrue(!sim.engine.unlockDevice(1, at(0, 0, 0), "x".getBytes()), "no password set");
        sim.engine.setDevicePassword(at(0, 0, 0), "pw".getBytes());
        assertTrue(!sim.engine.unlockDevice(1, at(0, 0, 0), "no".getBytes()));
        assertTrue(sim.engine.unlockDevice(1, at(0, 0, 0), "pw".getBytes()));
        assertTrue(sim.engine.isUnlocked(1, at(0, 0, 0)));
        assertTrue(!sim.engine.isUnlocked(2, at(0, 0, 0)));
        sim.engine.host(1).stop();
        assertTrue(!sim.engine.isUnlocked(1, at(0, 0, 0)));
        for (int i = 0; i < 2; i++) sim.engine.unlockDevice(1, at(0, 0, 0), "no".getBytes());
        Sim.expectCode("rate_limited", () -> sim.engine.unlockDevice(1, at(0, 0, 0), "pw".getBytes()));
    }
}
