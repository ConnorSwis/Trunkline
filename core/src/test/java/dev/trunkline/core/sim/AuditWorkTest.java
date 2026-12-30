package dev.trunkline.core.sim;

import static dev.trunkline.core.sim.Sim.address;
import static dev.trunkline.core.sim.Sim.at;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.trunkline.core.addr.Cidr;
import dev.trunkline.core.graph.Medium;
import dev.trunkline.core.graph.NodeKind;
import dev.trunkline.core.host.HostStack;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** How much derived state is rebuilt, which the audits found to be the cost of large networks. */
class AuditWorkTest {
    private final Sim sim = new Sim();

    @Test
    void programCallsDoNotRecomputeRoutes() {
        var hosts = sim.twoRouters();
        sim.tick(5);
        var before = sim.engine.work();
        for (int i = 0; i < 200; i++) {
            hosts[0].configureDhcp("eth0"); // changes nothing
        }
        assertEquals(before, sim.engine.work());
        for (int i = 0; i < 200; i++) {
            hosts[0].configureStatic("eth0", Cidr.parse("192.168.0." + (2 + i % 2) + "/24"), null, List.of());
            hosts[0].interfaces();
        }
        assertEquals(before.routeComputations(), sim.engine.work().routeComputations());
        hosts[0].configureDhcp("eth0");
        sim.addressed(hosts[0]);
        assertEquals("ok", sim.ping(hosts[0], address(hosts[1])));
    }

    @Test
    void manyComputersBootingTogetherDeriveStateFewTimes() {
        sim.device(NodeKind.ROUTER, 0, 0, 0);
        sim.cable(Medium.FIBER, 1, 61, 0, 0);
        var hosts = new ArrayList<HostStack>();
        for (int i = 0; i < 60; i++) hosts.add(sim.computer(i + 1, i + 1, 0, 1));
        sim.addressed(hosts.toArray(HostStack[]::new));
        var work = sim.engine.work();
        assertTrue(work.refreshes() < 10, work.toString());
        assertTrue(work.routeComputations() <= 2, work.toString());
        assertEquals(60, hosts.stream().map(Sim::address).distinct().count());
        assertEquals("ok", sim.ping(hosts.get(0), address(hosts.get(59))));
    }

    @Test
    void cableChangesInOneTickRebuildTheTopologyOnce() {
        sim.cable(Medium.FIBER, 0, 50, 0, 0);
        // A device at each end, so that taking cables out of the middle is a change of the network.
        sim.device(NodeKind.SWITCH, -1, 0, 0);
        sim.device(NodeKind.SWITCH, 51, 0, 0);
        sim.tick(1);
        long before = sim.engine.work().topologyBuilds();
        for (int x = 10; x < 30; x++) sim.engine.remove(at(x, 0, 0));
        sim.tick(3);
        assertEquals(before + 1, sim.engine.work().topologyBuilds());
    }
}
