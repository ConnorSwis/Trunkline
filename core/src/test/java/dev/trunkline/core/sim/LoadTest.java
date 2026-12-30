package dev.trunkline.core.sim;

import static dev.trunkline.core.sim.Sim.address;
import static dev.trunkline.core.sim.Sim.at;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.trunkline.core.engine.DropReason;
import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.engine.NetLimits;
import dev.trunkline.core.graph.Medium;
import dev.trunkline.core.graph.NodeKind;
import dev.trunkline.core.host.HostStack;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class LoadTest {
    /** Ticks needed to deliver 40 datagrams of 8 KiB over the given medium. */
    private static int ticksToDeliver(Medium medium) {
        var limits = new NetLimits();
        limits.portBurstBytes = 8192;
        limits.datagramQueueBytes = 1 << 20; // this measures the links, not the receive queue
        limits.copperBytesPerTick = 16 * 1024;
        var sim = new Sim(limits);
        var a = sim.computer(1, 0, 0, 0);
        sim.cable(medium, 1, 3, 0, 0);
        var b = sim.computer(2, 4, 0, 0);
        a.configureStatic("eth0", dev.trunkline.core.addr.Cidr.parse("192.168.0.1/24"), null, List.of());
        b.configureStatic("eth0", dev.trunkline.core.addr.Cidr.parse("192.168.0.2/24"), null, List.of());
        var sink = b.datagramOpen(9);
        var socket = a.datagramOpen(0);
        for (int i = 0; i < 40; i++) a.datagramSend(socket.id(), address(b), 9, new byte[8192]);
        int[] received = { 0 };
        return sim.until(() -> {
            while (b.datagramReceive(sink.id()) != null) received[0]++;
            return received[0] == 40;
        }, 200);
    }

    @Test
    void bandwidthFollowsTheMedium() {
        int copper = ticksToDeliver(Medium.COPPER);
        int fibre = ticksToDeliver(Medium.FIBER);
        assertTrue(copper >= 19 && copper <= 23, "copper: " + copper);
        assertTrue(fibre <= 3, "fibre: " + fibre);
    }

    @Test
    void aFullPortQueueDropsInsteadOfGrowing() {
        var limits = new NetLimits();
        limits.portQueuePackets = 8;
        limits.fiberBytesPerTick = 1024;
        limits.copperBytesPerTick = 1024;
        limits.portBurstBytes = 1024;
        var sim = new Sim(limits);
        var hosts = sim.lan(2);
        var socket = hosts.get(1).datagramOpen(0);
        int refused = 0;
        for (int i = 0; i < 40; i++) {
            try {
                hosts.get(1).datagramSend(socket.id(), address(hosts.get(0)), 9, new byte[4096]);
            } catch (NetException e) {
                assertEquals("queue_full", e.code);
                refused++;
            }
        }
        assertTrue(refused >= 30, "refused " + refused);
        assertTrue(sim.engine.metrics().inFlight() <= 10);
        assertTrue(sim.engine.metrics().drops(DropReason.QUEUE_FULL) >= 30);
    }

    @Test
    void theTickBudgetDefersWorkInsteadOfLosingIt() {
        var limits = new NetLimits();
        limits.hopsPerTick = 5;
        var sim = new Sim(limits);
        var hosts = sim.lan(2);
        var sink = hosts.get(0).datagramOpen(9);
        var socket = hosts.get(1).datagramOpen(0);
        for (int i = 0; i < 40; i++) hosts.get(1).datagramSend(socket.id(), address(hosts.get(0)), 9, new byte[1]);
        sim.tick(1);
        assertEquals(35, sim.engine.metrics().inFlight());
        sim.tick(7);
        int received = 0;
        while (hosts.get(0).datagramReceive(sink.id()) != null) received++;
        assertEquals(40, received);
    }

    @Test
    void computerThreadsMayUseTheEngineWhileTheServerTicks() throws InterruptedException {
        var sim = new Sim();
        var hosts = sim.lan(6);
        var server = hosts.getFirst();
        var sink = server.datagramOpen(9);
        var stop = new AtomicBoolean();
        var failure = new AtomicReference<Throwable>();
        var threads = hosts.subList(1, 6).stream().map(client -> new Thread(() -> {
            try {
                while (!stop.get()) {
                    var socket = client.datagramOpen(0);
                    try {
                        client.datagramSend(socket.id(), address(server), 9, new byte[10]);
                    } catch (NetException e) {
                        assertEquals("rate_limited", e.code);
                    }
                    client.interfaces();
                    client.routes();
                    client.sockets();
                    client.close(socket.id());
                }
            } catch (Throwable t) {
                failure.set(t);
            }
        })).toList();
        threads.forEach(Thread::start);
        for (int i = 0; i < 500; i++) {
            sim.engine.tick(++sim.tick);
            while (server.datagramReceive(sink.id()) != null) {
                // drain
            }
            if (i % 100 == 0) sim.engine.save();
        }
        stop.set(true);
        for (var thread : threads) thread.join(5000);
        assertNull(failure.get(), () -> failure.get().toString());
    }

    @Test
    void aRouterKeepsAnnouncingItsSubnetsAfterItChangesOwner() {
        var sim = new Sim();
        var hosts = sim.twoRouters();
        sim.device(NodeKind.ROUTER, 10, 0, 0, Map.of("owner", "carol"));
        sim.tick(2);
        assertEquals("ok", sim.ping(hosts[0], address(hosts[1])));
        assertNotNull(sim.engine.router(at(10, 0, 0)).ports().get(5).config().address());
    }

    @Test
    void aBuiltinPhoneHostGetsAnAddressAndItsOwnEvents() {
        var sim = new Sim();
        sim.lan(1);
        sim.device(NodeKind.PHONE, 1, 1, 0);
        HostStack phone = sim.engine.builtinHost(at(1, 1, 0));
        assertTrue(phone.id < 0);
        var seen = new java.util.ArrayList<String>();
        phone.setListener((name, args) -> seen.add(name));
        sim.addressed(phone);
        var socket = phone.datagramOpen(5060);
        var client = sim.engine.host(1);
        client.datagramSend(client.datagramOpen(0).id(), address(phone), 5060, new byte[] { 1 });
        sim.tick(3);
        assertTrue(seen.contains("trunkline_datagram"), seen.toString());
        assertNotNull(phone.datagramReceive(socket.id()));
    }
}
