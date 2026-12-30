package dev.trunkline.core.sim;

import static dev.trunkline.core.sim.Sim.address;
import static dev.trunkline.core.sim.Sim.at;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.trunkline.core.addr.Cidr;
import dev.trunkline.core.addr.Ip4;
import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.engine.NetLimits;
import dev.trunkline.core.firewall.Rule;
import dev.trunkline.core.graph.Medium;
import dev.trunkline.core.graph.NodeKind;
import dev.trunkline.core.host.HostStack;
import dev.trunkline.core.json.Json;
import dev.trunkline.core.phone.PhoneConfig;
import dev.trunkline.core.phone.PhoneState;
import dev.trunkline.core.registry.RootRegistry;
import dev.trunkline.core.security.Crypto;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Regression tests for the findings of the hardening audits. */
class AuditTest {
    private final Sim sim = new Sim();

    private HostStack registryClient() {
        var hosts = sim.twoRouters();
        sim.device(NodeKind.REGISTRY, -1, 1, 0);
        sim.tick(3);
        return hosts[1];
    }

    private int open(HostStack host) {
        int sid = host.connect(Ip4.REGISTRY, 43);
        sim.until(() -> host.socket(sid).state().equals("established"), 100);
        return sid;
    }

    private Map<?, ?> ask(HostStack host, int sid, String line) {
        var buffer = new StringBuilder();
        host.send(sid, (line + "\n").getBytes(StandardCharsets.UTF_8));
        sim.until(() -> {
            var data = host.receive(sid, 65_536);
            if (data != null) buffer.append(new String(data, StandardCharsets.UTF_8));
            return buffer.indexOf("\n") >= 0;
        }, 100);
        return (Map<?, ?>) Json.parse(buffer.substring(0, buffer.indexOf("\n")), 1 << 20);
    }

    private static Map<String, Object> signed(Crypto.KeyPair key, String op, String domain, String body, String nonce) {
        var message = "trunkline-registry-v1\n" + op + "\n" + domain + "\n" + nonce + "\n" + body;
        var request = new LinkedHashMap<String, Object>();
        request.put("op", op);
        request.put("domain", domain);
        request.put("nonce", nonce);
        request.put("pub", Crypto.toHex(key.publicKey()));
        request.put("body", body);
        request.put("sig", Crypto.toHex(Crypto.ed25519Sign(key.privateSeed(), message.getBytes(StandardCharsets.UTF_8))));
        return request;
    }

    private static Map<String, Object> handle(RootRegistry registry, Crypto.KeyPair key, String op, String domain,
            String body) {
        var session = new RootRegistry.Session();
        var nonce = (String) registry.handle(session, Map.of("op", "nonce"), 0).get("nonce");
        return registry.handle(session, signed(key, op, domain, body, nonce), 0);
    }

    @Test
    void connectThenCloseOnTheRegistryDoesNotThrowFromTick() {
        var client = registryClient();
        int sid = open(client);
        client.close(sid);
        sim.tick(20);
        int again = open(client);
        client.send(again, "{\"op\":\"nonce\"}\n".getBytes(StandardCharsets.UTF_8));
        client.close(again);
        sim.tick(20);
        assertEquals(true, ask(client, open(client), "{\"op\":\"nonce\"}").get("ok"));
    }

    @Test
    void aRecordSetTooLargeToStoreIsRefused() {
        var registry = new RootRegistry();
        var key = Crypto.ed25519KeyPair();
        assertEquals(true, handle(registry, key, "register", "a.craft", "{}").get("ok"));
        var records = new ArrayList<Map<String, Object>>();
        for (int i = 0; i < 55; i++) records.add(Map.of("n", "a.craft", "t", "TXT", "s", "\uD83D\uDE00".repeat(256)));
        var reply = handle(registry, key, "set-records", "a.craft", Json.write(Map.of("serial", 1L, "records", records)));
        assertEquals("too_large", reply.get("code"), String.valueOf(reply.get("ok")));
    }

    @Test
    void theDefaultLeaseIsNinetyDays() {
        var registry = new RootRegistry();
        var reply = handle(registry, Crypto.ed25519KeyPair(), "register", "a.craft", "{}");
        assertEquals(90L * 24 * 3600, ((Number) reply.get("expiresIn")).longValue());
    }

    @Test
    void oneComputerCannotFillTheRegistry() {
        var client = registryClient();
        int sid = -1;
        for (int i = 0; i < 45; i++) {
            if (i % 15 == 0) sid = open(client);
            var nonce = (String) ask(client, sid, "{\"op\":\"nonce\"}").get("nonce");
            ask(client, sid, Json.write(signed(Crypto.ed25519KeyPair(), "register", "d" + i + ".craft", "{}", nonce)));
        }
        int held = sim.engine.registry().domains().size();
        assertTrue(held <= 16, "one computer registered " + held);
    }

    @Test
    void oneComputerCannotHoldEveryRegistryConnection() {
        sim.twoRouters();
        sim.device(NodeKind.REGISTRY, -1, 1, 0);
        var attacker = sim.engine.host(1);
        var victim = sim.engine.host(2);
        sim.tick(3);
        var held = new ArrayList<Integer>();
        for (int i = 0; i < 64; i++) {
            held.add(attacker.connect(Ip4.REGISTRY, 43));
            sim.tick(1);
        }
        for (int round = 0; round < 4; round++) {
            sim.tick(400);
            for (int sid : held) {
                try {
                    attacker.send(sid, new byte[] { ' ' });
                } catch (NetException e) {
                    // closed by the server
                }
                sim.tick(1);
            }
            int sid = open(victim);
            assertEquals(true, ask(victim, sid, "{\"op\":\"nonce\"}").get("ok"));
            victim.close(sid);
        }
    }

    @Test
    void dhcpRenewIsRateLimited() {
        var hosts = sim.lan(2);
        for (int i = 0; i < 5000; i++) hosts.get(0).renew("eth0");
        assertTrue(sim.engine.metrics().inFlight() <= 4, "queued " + sim.engine.metrics().inFlight());
        for (int i = 0; i < 5000; i++) {
            hosts.get(0).release("eth0");
            hosts.get(0).renew("eth0");
        }
        assertTrue(sim.engine.metrics().inFlight() <= 100, "queued " + sim.engine.metrics().inFlight());
        sim.addressed(hosts.get(0));
    }

    @Test
    void floodingComputersDoNotStarveTheOthers() {
        var limits = new NetLimits();
        limits.hopsPerTick = 100;
        limits.maxInFlight = 512;
        var crowded = new Sim(limits);
        var hosts = crowded.lan(14);
        var target = hosts.get(13);
        target.datagramOpen(9);
        var sockets = new int[12];
        for (int i = 0; i < 12; i++) sockets[i] = hosts.get(i).datagramOpen(0).id();
        for (int round = 0; round < 30; round++) flood(hosts, sockets, address(target), crowded);
        var victim = hosts.get(12);
        int received = 0;
        var inbox = target.datagramOpen(10);
        var out = victim.datagramOpen(0);
        for (int round = 0; round < 20; round++) {
            flood(hosts, sockets, address(target), crowded);
            victim.datagramSend(out.id(), address(target), 10, new byte[] { 1 });
            while (target.datagramReceive(inbox.id()) != null) received++;
        }
        assertTrue(received >= 18, "only " + received + " of 20 arrived");
    }

    private static void flood(List<HostStack> hosts, int[] sockets, Ip4 to, Sim sim) {
        for (int i = 0; i < sockets.length; i++) {
            for (int n = 0; n < 40; n++) {
                try {
                    hosts.get(i).datagramSend(sockets[i], to, 9, new byte[1]);
                } catch (NetException e) {
                    break;
                }
            }
        }
        sim.tick(1);
    }

    @Test
    void repliesOfAllowedTrafficPassADefaultDenyFirewall() {
        var hosts = sim.twoRouters();
        var a = hosts[0];
        var b = hosts[1];
        sim.tick(5);
        var rules = List.of(new Rule(true, "stream", null, null, 80, 80), new Rule(true, "datagram", null, null, 53, 53),
                new Rule(false, null, null, null, 0, 0));
        sim.engine.router(at(0, 0, 0)).setFirewall(rules);
        var server = b.datagramOpen(53);
        var client = a.datagramOpen(0);
        a.datagramSend(client.id(), address(b), 53, new byte[] { 1 });
        var got = new HostStack.Datagram[1];
        sim.until(() -> (got[0] = b.datagramReceive(server.id())) != null, 100);
        b.datagramSend(server.id(), got[0].address(), got[0].port(), new byte[] { 2 });
        sim.until(() -> a.datagramReceive(client.id()) != null, 100);
        int listener = b.listen(80, 4);
        int sid = a.connect(address(b), 80);
        sim.until(() -> b.accept(listener) != null, 200);
        sim.until(() -> a.socket(sid).state().equals("established"), 200);
        // Something nobody asked for is still stopped.
        var unasked = a.datagramOpen(4000);
        b.datagramSend(server.id(), address(a), 4000, new byte[] { 3 });
        sim.tick(40);
        assertEquals(null, a.datagramReceive(unasked.id()));
    }

    @Test
    void aCutLinkIsNotReportedAsAComputerBeingOff() {
        sim.device(NodeKind.SWITCH, 0, 0, 0);
        sim.device(NodeKind.SWITCH, 1, 0, 0);
        var a = sim.computer(1, -1, 0, 0);
        var b = sim.computer(2, 2, 0, 0);
        a.configureStatic("eth0", Cidr.parse("192.168.0.1/24"), null, List.of());
        b.configureStatic("eth0", Cidr.parse("192.168.0.2/24"), null, List.of());
        sim.tick(3);
        assertEquals("ok", sim.ping(a, Ip4.parse("192.168.0.2")));
        sim.engine.remove(at(1, 0, 0));
        sim.device(NodeKind.SWITCH, 2, 1, 0);
        sim.device(NodeKind.SWITCH, 2, 0, 1);
        sim.tick(3);
        assertEquals("unreachable", sim.ping(a, Ip4.parse("192.168.0.2")));
    }

    @Test
    void aBareNumberReachesAPhoneOnTheSameRouterWithoutAnExchange() {
        sim.device(NodeKind.ROUTER, 0, 0, 0);
        sim.cable(Medium.FIBER, 1, 3, 0, 0);
        sim.device(NodeKind.PHONE, 1, 1, 0);
        sim.device(NodeKind.PHONE, 2, 1, 0);
        var phones = sim.engine.phones();
        int one = phones.hostId(at(1, 1, 0));
        int two = phones.hostId(at(2, 1, 0));
        phones.configure(one, new PhoneConfig("101", null, null, null, null));
        phones.configure(two, new PhoneConfig("202", null, null, null, null));
        sim.addressed(sim.engine.host(one), sim.engine.host(two));
        phones.dial(one, "202", true);
        sim.until(() -> phones.status(two).state() == PhoneState.RINGING_IN, 100);
    }
}
