package dev.trunkline.core.sim;

import static dev.trunkline.core.sim.Sim.address;
import static dev.trunkline.core.sim.Sim.at;
import static dev.trunkline.core.sim.Sim.expectCode;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.trunkline.core.addr.Ip4;
import dev.trunkline.core.engine.DropReason;
import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.engine.NetLimits;
import dev.trunkline.core.host.HostStack;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

class SocketTest {
    private record Pair(HostStack client, int out, HostStack server, int in, int listener) {
    }

    private static Pair open(Sim sim, HostStack client, HostStack server) {
        int listener = server.listen(80, 8);
        int out = client.connect(address(server), 80);
        var accepted = new HostStack.Accepted[1];
        sim.until(() -> (accepted[0] = server.accept(listener)) != null, 400);
        sim.until(() -> !sim.events(client.id, "trunkline_connected").isEmpty(), 400);
        return new Pair(client, out, server, accepted[0].id(), listener);
    }

    /** Streams {@code data} one way, reading at most {@code readSize} a tick, and returns what arrived. */
    private static byte[] transfer(Sim sim, HostStack from, int out, HostStack to, int in, byte[] data, int readSize,
            int maxTicks) {
        var received = new ByteArrayOutputStream();
        int[] offset = { 0 };
        boolean[] shut = { false };
        sim.until(() -> {
            if (offset[0] < data.length) {
                offset[0] += from.send(out, Arrays.copyOfRange(data, offset[0], Math.min(data.length, offset[0] + 16_384)));
            } else if (!shut[0]) {
                from.shutdown(out);
                shut[0] = true;
            }
            try {
                var part = to.receive(in, readSize);
                if (part != null) received.writeBytes(part);
                return false;
            } catch (NetException e) {
                assertEquals("closed", e.code);
                return true;
            }
        }, maxTicks);
        return received.toByteArray();
    }

    private static byte[] random(int size) {
        var data = new byte[size];
        new Random(size).nextBytes(data);
        return data;
    }

    @Test
    void streamsCarryBytesBothWaysAndCloseCleanly() {
        var sim = new Sim();
        var hosts = sim.twoRouters();
        var pair = open(sim, hosts[0], hosts[1]);
        var info = pair.client().socket(pair.out());
        assertEquals("established", info.state());
        assertEquals(80, info.remotePort());
        assertTrue(info.localPort() >= 49152);
        var up = random(100_000);
        assertArrayEquals(up, transfer(sim, pair.client(), pair.out(), pair.server(), pair.in(), up, 65_536, 2000));
        var down = random(50_000);
        assertArrayEquals(down, transfer(sim, pair.server(), pair.in(), pair.client(), pair.out(), down, 65_536, 2000));
        expectCode("closed", () -> pair.client().send(pair.out(), new byte[1]));
        pair.client().close(pair.out());
        pair.server().close(pair.in());
        expectCode("closed", () -> pair.client().close(pair.out()));
        assertEquals(List.of("listener"), pair.server().sockets().stream().map(s -> s.type()).toList());
        sim.tick(400);
        assertEquals(0, sim.engine.metrics().inFlight());
    }

    @Test
    void streamsSurviveLossDuplicationReorderingAndDelay() {
        var sim = new Sim();
        var hosts = sim.twoRouters();
        var pair = open(sim, hosts[0], hosts[1]);
        sim.engine.faults().loss(0.08).duplicate(0.15).reorder(0.2).delay(30, 80);
        var data = random(200_000);
        assertArrayEquals(data, transfer(sim, pair.client(), pair.out(), pair.server(), pair.in(), data, 65_536, 20_000));
        assertTrue(sim.engine.metrics().drops(DropReason.LOSS) > 0);
    }

    @Test
    void connectionsCanBeOpenedOverALossyNetwork() {
        var sim = new Sim();
        var hosts = sim.twoRouters();
        sim.engine.faults().loss(0.15).duplicate(0.2);
        var pair = open(sim, hosts[0], hosts[1]);
        var data = random(5000);
        assertArrayEquals(data, transfer(sim, pair.client(), pair.out(), pair.server(), pair.in(), data, 4096, 5000));
    }

    @Test
    void aSlowReaderPushesBackAndTheWriterIsToldWhenThereIsRoom() {
        var sim = new Sim();
        var hosts = sim.twoRouters();
        var pair = open(sim, hosts[0], hosts[1]);
        var client = pair.client();
        var data = random(120_000);
        int accepted = client.send(pair.out(), data);
        assertEquals(32_768, accepted, "one window is buffered");
        for (int i = 0; i < 100; i++) {
            accepted += client.send(pair.out(), Arrays.copyOfRange(data, accepted, data.length));
            sim.tick(1);
        }
        assertEquals(65_536, accepted, "the receiver holds one window and the sender one more, no further");
        assertEquals(0, client.send(pair.out(), new byte[10]));
        sim.tick(1200); // a full receiver that is alive must not be timed out
        assertEquals("established", client.socket(pair.out()).state());
        sim.events.clear();
        var first = pair.server().receive(pair.in(), Integer.MAX_VALUE);
        assertEquals(32_768, first.length);
        sim.until(() -> !sim.events(1, "trunkline_writable").isEmpty(), 200);
        assertEquals(1, sim.events(1, "trunkline_writable").size());
    }

    @Test
    void readinessEventsAreCoalesced() {
        var sim = new Sim();
        var hosts = sim.twoRouters();
        var pair = open(sim, hosts[0], hosts[1]);
        for (int i = 0; i < 10; i++) {
            pair.client().send(pair.out(), new byte[100]);
            sim.tick(2);
        }
        assertEquals(1, sim.events(2, "trunkline_readable").size());
        assertEquals(1000, pair.server().receive(pair.in(), 5000).length);
        assertNull(pair.server().receive(pair.in(), 5000));
        pair.client().send(pair.out(), new byte[1]);
        sim.tick(3);
        assertEquals(2, sim.events(2, "trunkline_readable").size());
    }

    @Test
    void dataAndCloseThatArriveBeforeAcceptAreReportedAfterIt() {
        var sim = new Sim();
        var hosts = sim.twoRouters();
        int listener = hosts[1].listen(80, 4);
        int out = hosts[0].connect(address(hosts[1]), 80);
        sim.until(() -> !sim.events(1, "trunkline_connected").isEmpty(), 40);
        hosts[0].send(out, new byte[] { 1 });
        hosts[0].shutdown(out);
        sim.tick(10);
        assertTrue(sim.events(2, "trunkline_readable").isEmpty());
        int in = hosts[1].accept(listener).id();
        sim.tick(1);
        assertEquals(List.of(in), sim.events(2, "trunkline_readable").getFirst().args());
        assertEquals(List.of(in, "closed"), sim.events(2, "trunkline_closed").getFirst().args());
        assertArrayEquals(new byte[] { 1 }, hosts[1].receive(in, 10));
    }

    @Test
    void aClosedPortRefusesAndAnAbsentHostTimesOutAsDown() {
        var sim = new Sim();
        var hosts = sim.twoRouters();
        int refused = hosts[0].connect(address(hosts[1]), 81);
        sim.until(() -> !sim.events(1, "trunkline_closed").isEmpty(), 40);
        assertEquals(List.of(refused, "refused"), sim.events(1, "trunkline_closed").getFirst().args());
        expectCode("closed", () -> hosts[0].receive(refused, 10));
        hosts[0].close(refused);
        sim.events.clear();
        var target = address(hosts[1]);
        hosts[1].stop();
        int down = hosts[0].connect(target, 80);
        int ticks = sim.until(() -> !sim.events(1, "trunkline_closed").isEmpty(), 250);
        assertTrue(ticks >= 100, "bounded but not instant: " + ticks);
        assertEquals(List.of(down, "host_down"), sim.events(1, "trunkline_closed").getFirst().args());
    }

    @Test
    void aRebootedPeerResetsTheConnection() {
        var sim = new Sim();
        var hosts = sim.twoRouters();
        var pair = open(sim, hosts[0], hosts[1]);
        pair.server().stop();
        pair.server().start();
        sim.addressed(pair.server());
        pair.client().send(pair.out(), new byte[10]);
        sim.until(() -> !sim.events(1, "trunkline_closed").isEmpty(), 200);
        assertEquals("reset", sim.events(1, "trunkline_closed").getFirst().args().get(1));
        expectCode("reset", () -> pair.client().receive(pair.out(), 10));
    }

    @Test
    void aShortPartitionIsRiddenOutAndALongOneTimesOut() {
        var sim = new Sim();
        var hosts = sim.twoRouters();
        var pair = open(sim, hosts[0], hosts[1]);
        var side = java.util.Set.of(at(10, 0, 0), at(11, 0, 0), at(12, 0, 0));
        sim.engine.faults().partition(side);
        pair.client().send(pair.out(), new byte[] { 42 });
        sim.tick(100);
        sim.engine.faults().heal();
        sim.until(() -> pair.server().socket(pair.in()).readable(), 400);
        assertArrayEquals(new byte[] { 42 }, pair.server().receive(pair.in(), 10));

        sim.engine.faults().partition(side);
        pair.client().send(pair.out(), new byte[] { 43 });
        sim.until(() -> !sim.events(1, "trunkline_closed").isEmpty(), 1500);
        assertEquals("timeout", sim.events(1, "trunkline_closed").getFirst().args().get(1));
    }

    @Test
    void idleConnectionsToAVanishedPeerAreEventuallyDropped() {
        var limits = new NetLimits();
        limits.keepaliveTicks = 100;
        var sim = new Sim(limits);
        var hosts = sim.twoRouters();
        var pair = open(sim, hosts[0], hosts[1]);
        sim.tick(1000);
        assertEquals("established", pair.client().socket(pair.out()).state(), "a live peer answers keepalives");
        pair.server().stop();
        sim.until(() -> !sim.events(1, "trunkline_closed").isEmpty(), 400);
        assertEquals("timeout", sim.events(1, "trunkline_closed").getFirst().args().get(1));
    }

    @Test
    void manyConcurrentClientsAreServedWithoutCrosstalk() {
        var sim = new Sim();
        var hosts = sim.lan(21);
        var server = hosts.getFirst();
        int listener = server.listen(80, 32);
        var clients = hosts.subList(1, 21);
        var sids = clients.stream().map(c -> c.connect(address(server), 80)).toList();
        var accepted = new ArrayList<HostStack.Accepted>();
        sim.until(() -> {
            var next = server.accept(listener);
            if (next != null) accepted.add(next);
            return accepted.size() == 20;
        }, 400);
        for (int i = 0; i < 20; i++) assertEquals(1, clients.get(i).send(sids.get(i), new byte[] { (byte) i }));
        sim.tick(5);
        for (var connection : accepted) {
            var data = server.receive(connection.id(), 10);
            assertEquals(address(clients.get(data[0])), connection.address());
            server.send(connection.id(), new byte[] { data[0], data[0] });
        }
        sim.tick(5);
        for (int i = 0; i < 20; i++) {
            assertArrayEquals(new byte[] { (byte) i, (byte) i }, clients.get(i).receive(sids.get(i), 10));
        }
    }

    @Test
    void theBacklogBoundsPendingConnections() {
        var sim = new Sim();
        var hosts = sim.lan(2);
        int listener = hosts.get(0).listen(80, 3);
        for (int i = 0; i < 6; i++) hosts.get(1).connect(address(hosts.get(0)), 80);
        sim.tick(20);
        assertEquals(3, sim.events(2, "trunkline_connected").size());
        assertTrue(sim.engine.metrics().drops(DropReason.SOCKET_FULL) > 0);
        assertNotNull(hosts.get(0).accept(listener));
        sim.until(() -> sim.events(2, "trunkline_connected").size() == 4, 200);
        hosts.get(0).close(listener);
        sim.tick(10);
        assertTrue(sim.events(2, "trunkline_closed").size() >= 2, "waiting connections are reset");
    }

    @Test
    void socketAndPortLimitsAndArgumentsAreEnforced() {
        var sim = new Sim();
        var host = sim.lan(1).getFirst();
        var first = host.datagramOpen(1000);
        expectCode("in_use", () -> host.datagramOpen(1000));
        expectCode("invalid", () -> host.datagramOpen(70_000));
        expectCode("invalid", () -> host.listen(0, 1));
        expectCode("invalid", () -> host.listen(1, 1000));
        host.listen(1000, 1); // stream and datagram ports are separate
        expectCode("in_use", () -> host.listen(1000, 1));
        expectCode("invalid", () -> host.send(first.id(), new byte[1]));
        expectCode("closed", () -> host.send(999, new byte[1]));
        expectCode("too_large", () -> host.datagramSend(first.id(), address(host), 1000, new byte[8193]));
        for (int i = host.sockets().size(); i < 64; i++) host.datagramOpen(0);
        expectCode("limit", () -> host.datagramOpen(0));
        expectCode("limit", () -> host.connect(address(host), 1000));
    }

    @Test
    void datagramQueuesAreBoundedAndSendersAreRateLimited() {
        var sim = new Sim();
        var hosts = sim.lan(2);
        var sink = hosts.get(0).datagramOpen(9);
        var socket = hosts.get(1).datagramOpen(0);
        int refused = 0;
        for (int tick = 0; tick < 20; tick++) {
            for (int i = 0; i < 500; i++) {
                try {
                    hosts.get(1).datagramSend(socket.id(), address(hosts.get(0)), 9, new byte[1000]);
                } catch (NetException e) {
                    assertTrue(e.code.equals("rate_limited") || e.code.equals("queue_full"), e.code);
                    refused++;
                }
            }
            assertTrue(sim.engine.metrics().inFlight() <= new NetLimits().portQueuePackets * 4);
            sim.tick(1);
        }
        assertTrue(refused > 8000, "refused " + refused);
        int queued = 0;
        while (hosts.get(0).datagramReceive(sink.id()) != null) queued++;
        assertEquals(64, queued);
        assertTrue(sim.engine.metrics().drops(DropReason.SOCKET_FULL) > 0);
        assertEquals(1, sim.events(1, "trunkline_datagram").size());
    }

    @Test
    void broadcastsStayInTheSegmentAndAreRateLimited() {
        var sim = new Sim();
        var hosts = sim.twoRouters();
        var local = sim.computer(3, -1, 1, 0);
        sim.addressed(local);
        var near = local.datagramOpen(9);
        var far = hosts[1].datagramOpen(9);
        var socket = hosts[0].datagramOpen(0);
        int refused = 0;
        for (int i = 0; i < 50; i++) {
            try {
                hosts[0].datagramSend(socket.id(), Ip4.BROADCAST, 9, new byte[] { 1 });
            } catch (NetException e) {
                assertEquals("rate_limited", e.code);
                refused++;
            }
        }
        sim.tick(5);
        assertEquals(30, refused);
        assertNotNull(local.datagramReceive(near.id()));
        assertNull(hosts[1].datagramReceive(far.id()));
    }

    @Test
    void aComputerCanTalkToItself() {
        var sim = new Sim();
        var host = sim.lan(1).getFirst();
        var server = host.datagramOpen(9);
        var socket = host.datagramOpen(0);
        host.datagramSend(socket.id(), Ip4.LOOPBACK, 9, new byte[] { 5 });
        sim.tick(2);
        assertEquals(Ip4.LOOPBACK, host.datagramReceive(server.id()).address());
        var pair = open(sim, host, host);
        host.send(pair.out(), new byte[] { 1, 2 });
        sim.tick(3);
        assertArrayEquals(new byte[] { 1, 2 }, host.receive(pair.in(), 10));
    }
}
