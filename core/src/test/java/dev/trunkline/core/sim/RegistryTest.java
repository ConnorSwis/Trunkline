package dev.trunkline.core.sim;

import static dev.trunkline.core.sim.Sim.address;
import static dev.trunkline.core.sim.Sim.at;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.trunkline.core.addr.Ip4;
import dev.trunkline.core.engine.NetEngine;
import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.engine.NetLimits;
import dev.trunkline.core.graph.NodeKind;
import dev.trunkline.core.host.HostStack;
import dev.trunkline.core.json.Json;
import dev.trunkline.core.security.Crypto;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.Test;

class RegistryTest {
    private final Sim sim = new Sim();
    private final Crypto.KeyPair alice = Crypto.ed25519KeyPair();
    private final Crypto.KeyPair mallory = Crypto.ed25519KeyPair();

    /** A registry on router A's side, the client behind router B. */
    private HostStack client() {
        var hosts = sim.twoRouters();
        sim.device(NodeKind.REGISTRY, -1, 1, 0);
        sim.tick(3);
        return hosts[1];
    }

    private final class Connection {
        final HostStack host;
        final int sid;
        final ByteArrayOutputStream buffer = new ByteArrayOutputStream();

        Connection(HostStack host) {
            this.host = host;
            sid = host.connect(Ip4.REGISTRY, 43);
            sim.until(() -> host.socket(sid).state().equals("established"), 100);
        }

        @SuppressWarnings("unchecked")
        Map<String, Object> raw(String line) {
            host.send(sid, (line + "\n").getBytes(StandardCharsets.UTF_8));
            sim.until(() -> {
                var data = host.receive(sid, 65_536);
                if (data != null) buffer.writeBytes(data);
                return buffer.toString(StandardCharsets.UTF_8).indexOf('\n') >= 0;
            }, 100);
            var text = buffer.toString(StandardCharsets.UTF_8);
            buffer.reset();
            buffer.writeBytes(text.substring(text.indexOf('\n') + 1).getBytes(StandardCharsets.UTF_8));
            return (Map<String, Object>) Json.parse(text.substring(0, text.indexOf('\n')), 1 << 20);
        }

        Map<String, Object> call(Object... pairs) {
            var request = new LinkedHashMap<String, Object>();
            for (int i = 0; i < pairs.length; i += 2) request.put((String) pairs[i], pairs[i + 1]);
            return raw(Json.write(request));
        }

        String nonce() {
            return (String) call("op", "nonce").get("nonce");
        }

        Map<String, Object> request(Crypto.KeyPair key, String op, String domain, String body, String nonce) {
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

        Map<String, Object> signed(Crypto.KeyPair key, String op, String domain, String body) {
            return raw(Json.write(request(key, op, domain, body, nonce())));
        }
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> dns(HostStack host, String name, String type) {
        var socket = host.datagramOpen(0);
        host.datagramSend(socket.id(), Ip4.REGISTRY, 53,
                Json.writeBytes(Map.of("v", 1, "id", 7, "q", name, "t", type, "rd", true)));
        var reply = new HostStack.Datagram[1];
        sim.until(() -> (reply[0] = host.datagramReceive(socket.id())) != null, 100);
        assertEquals(Ip4.REGISTRY, reply[0].address());
        assertEquals(53, reply[0].port());
        host.close(socket.id());
        var message = (Map<String, Object>) Json.parse(reply[0].data(), 8192);
        assertEquals(name, message.get("q"), "the question is echoed as asked");
        assertEquals(type, message.get("t"));
        return message;
    }

    @Test
    void registrationRecordsAndDnsAnswersThroughTheNetwork() {
        var client = client();
        assertEquals("ok", sim.ping(client, Ip4.REGISTRY));
        var registry = new Connection(client);
        assertEquals(true, registry.call("op", "check", "domain", "acme.craft").get("available"));
        assertEquals(true, registry.signed(alice, "register", "acme.craft", "{}").get("ok"));
        assertEquals(false, registry.call("op", "check", "domain", "acme.craft").get("available"));
        var records = """
                {"serial":1,"records":[{"n":"acme.craft","t":"A","a":"10.0.1.10"},
                {"n":"www.acme.craft","t":"CNAME","d":"acme.craft","ttl":1},
                {"n":"*.dev.acme.craft","t":"A","a":"10.0.1.11"},
                {"n":"acme.craft","t":"MX","p":10,"d":"mail.acme.craft"},
                {"n":"_irc._stream.acme.craft","t":"SRV","p":0,"w":0,"port":6667,"d":"acme.craft"},
                {"n":"acme.craft","t":"TXT","s":"hello"}]}""";
        assertEquals(true, registry.signed(alice, "set-records", "acme.craft", records).get("ok"));
        assertEquals("invalid", registry.signed(alice, "set-records", "acme.craft", records).get("code"), "serial replay");

        var www = dns(client, "WWW.acme.craft", "A");
        assertEquals("ok", www.get("rc"));
        assertEquals(true, www.get("aa"));
        var answers = (List<?>) www.get("an");
        assertEquals("CNAME", ((Map<?, ?>) answers.get(0)).get("t"));
        assertEquals(5L, ((Map<?, ?>) answers.get(0)).get("ttl"));
        assertEquals("10.0.1.10", ((Map<?, ?>) answers.get(1)).get("a"));
        assertEquals("10.0.1.11", ((Map<?, ?>) ((List<?>) dns(client, "x.dev.acme.craft", "A").get("an")).get(0)).get("a"));
        assertEquals(1, ((List<?>) dns(client, "_irc._stream.acme.craft", "SRV").get("an")).size());
        assertEquals("nxdomain", dns(client, "no.acme.craft", "A").get("rc"));
        assertEquals("nxdomain", dns(client, "other.craft", "A").get("rc"));
        assertEquals("ok", dns(client, "craft", "NS").get("rc"));
        assertEquals("nxdomain", dns(client, "example.invalid", "A").get("rc"));

        assertEquals(true, registry.signed(alice, "set-ns", "acme.craft",
                "{\"ns\":[{\"host\":\"ns1.acme.craft\",\"a\":\"10.0.2.53\"}]}").get("ok"));
        var delegated = dns(client, "www.acme.craft", "A");
        assertEquals(false, delegated.get("aa"));
        assertTrue(((List<?>) delegated.get("an")).isEmpty());
        assertEquals("ns1.acme.craft", ((Map<?, ?>) ((List<?>) delegated.get("ns")).get(0)).get("d"));
        assertEquals("10.0.2.53", ((Map<?, ?>) ((List<?>) delegated.get("ar")).get(0)).get("a"));
    }

    @Test
    void aSignInPageByNameIsFoundSoonAfterTheNameIsPublished() {
        var client = client();
        var registry = new Connection(client);
        var router = sim.engine.router(Sim.at(10, 0, 0));
        var far = sim.engine.router(Sim.at(0, 0, 0)).leases().getFirst().lease().address();
        router.setRules(new dev.trunkline.core.service.AccessRules(false, "https://town.craft/", List.of()));
        sim.tick(30);
        assertEquals("restricted", sim.ping(client, far), "the name is not there yet");

        assertEquals(true, registry.signed(alice, "register", "town.craft", "{}").get("ok"));
        assertEquals(true, registry.signed(alice, "set-records", "town.craft",
                "{\"serial\":1,\"records\":[{\"n\":\"town.craft\",\"t\":\"A\",\"a\":\"" + far + "\"}]}")
                .get("ok"));
        sim.tick(12);
        assertEquals("ok", sim.ping(client, far), "the sign-in page is reachable");
    }

    @Test
    void hijackReplayAndForgeryAreRefused() {
        var client = client();
        var registry = new Connection(client);
        assertEquals(true, registry.signed(alice, "register", "bank.craft", "{}").get("ok"));
        assertEquals("exists", registry.signed(mallory, "register", "bank.craft", "{}").get("code"));
        for (var op : new String[] { "renew", "release" }) {
            assertEquals("denied", registry.signed(mallory, op, "bank.craft", "{}").get("code"));
        }
        assertEquals("denied", registry.signed(mallory, "transfer", "bank.craft",
                "{\"newPub\":\"" + Crypto.toHex(mallory.publicKey()) + "\"}").get("code"));

        // Alice's genuine request, captured and sent again: on the same connection and on another one.
        var captured = Json.write(registry.request(alice, "renew", "bank.craft", "{}", registry.nonce()));
        assertEquals(true, registry.raw(captured).get("ok"));
        assertEquals("expired", registry.raw(captured).get("code"));
        var other = new Connection(client);
        other.nonce();
        assertEquals("expired", other.raw(captured).get("code"));

        // Alice's signature with a changed body, domain or operation.
        var request = registry.request(alice, "set-records", "bank.craft", "{\"serial\":1,\"records\":[]}", registry.nonce());
        request.put("body", "{\"serial\":2,\"records\":[]}");
        assertEquals("denied", registry.raw(Json.write(request)).get("code"));
        var renamed = registry.request(alice, "renew", "bank.craft", "{}", registry.nonce());
        renamed.put("op", "release");
        assertEquals("denied", registry.raw(Json.write(renamed)).get("code"));

        // A nonce is only good for a minute.
        var stale = registry.request(alice, "renew", "bank.craft", "{}", registry.nonce());
        for (int i = 0; i < 3; i++) {
            sim.tick(450);
            registry.call("op", "info", "domain", "bank.craft");
        }
        assertEquals("expired", registry.raw(Json.write(stale)).get("code"));

        assertEquals("invalid", registry.signed(alice, "set-records", "bank.craft",
                "{\"serial\":9,\"records\":[{\"n\":\"other.craft\",\"t\":\"A\",\"a\":\"10.0.0.1\"}]}").get("code"));
        assertEquals(Crypto.toHex(alice.publicKey()), sim.engine.registry().owner("bank.craft"));
    }

    @Test
    void anOwnerQuotaOfMinusOneIsUnlimitedAndOfZeroAllowsNone() {
        var client = client();
        var root = sim.engine.registry();
        root.quotaPerOwner = 0;
        var registry = new Connection(client);
        assertEquals("limit", registry.signed(alice, "register", "a.craft", "{}").get("code"));
        root.quotaPerOwner = -1;
        for (int i = 0; i < 12; i++) {
            assertEquals(true, registry.signed(alice, "register", "n" + i + ".craft", "{}").get("ok"), "domain " + i);
        }
    }

    @Test
    void quotasExpiryAndNewTlds() {
        var client = client();
        var root = sim.engine.registry();
        root.quotaPerOwner = 2;
        root.expiryTicks = 2000;
        root.graceTicks = 1000;
        var registry = new Connection(client);
        assertEquals(true, registry.signed(alice, "register", "a.craft", "{}").get("ok"));
        assertEquals(true, registry.signed(alice, "register", "b.net", "{}").get("ok"));
        assertEquals("limit", registry.signed(alice, "register", "c.mc", "{}").get("code"));
        assertEquals("denied", registry.signed(mallory, "register", "evil", "{}").get("code"));
        assertEquals("invalid", registry.signed(mallory, "register", "a.zzz", "{}").get("code"));
        assertEquals("invalid", registry.signed(mallory, "register", "UP.craft", "{}").get("code"));
        sim.tick(2100);
        assertEquals("nxdomain", dns(client, "a.craft", "A").get("rc"), "expired names stop resolving");
        assertEquals("exists", new Connection(client).signed(mallory, "register", "a.craft", "{}").get("code"),
                "but are held through the grace period");
        sim.tick(1000);
        assertEquals(true, new Connection(client).signed(mallory, "register", "a.craft", "{}").get("ok"));
    }

    @Test
    void malformedInputNeverStopsTheRegistry() {
        var client = client();
        var registry = new Connection(client);
        for (var bad : new String[] { "nonsense", "[]", "{}", "{\"op\":5}", "{\"op\":\"explode\"}", "{\"op\":\"check\"}",
                "{\"op\":\"register\",\"domain\":\"x.craft\"}", "[".repeat(100), "" }) {
            assertEquals("invalid", registry.raw(bad).get("code"), bad);
        }
        var socket = client.datagramOpen(0);
        var random = new Random(5);
        for (int i = 0; i < 200; i++) {
            var junk = new byte[random.nextInt(600)];
            random.nextBytes(junk);
            client.datagramSend(socket.id(), Ip4.REGISTRY, 53, junk);
            if (i % 20 == 0) sim.tick(1);
        }
        client.datagramSend(socket.id(), Ip4.REGISTRY, 53, "{\"id\":1,\"v\":9}".getBytes());
        sim.tick(10);
        assertEquals("format", ((Map<?, ?>) Json.parse(client.datagramReceive(socket.id()).data(), 8192)).get("rc"));
        assertNull(client.datagramReceive(socket.id()));

        // A line longer than the limit ends the connection with an error.
        var flood = new Connection(client);
        var chunk = new byte[16_000];
        int sent = 0;
        for (int i = 0; i < 100 && sent < 80_000; i++) {
            try {
                sent += client.send(flood.sid, chunk);
            } catch (NetException e) {
                break;
            }
            sim.tick(2);
        }
        sim.tick(20);
        assertTrue(sim.events(client.id, "trunkline_closed").stream().anyMatch(e -> e.args().getFirst().equals(flood.sid)));
        assertEquals(true, new Connection(client).call("op", "check", "domain", "ok.craft").get("ok"));
    }

    @Test
    void idleConnectionsAreClosedAndOwnershipSurvivesARestart() {
        var client = client();
        var registry = new Connection(client);
        assertEquals(true, registry.signed(alice, "register", "keep.craft", "{}").get("ok"));
        sim.tick(700);
        assertTrue(sim.events(client.id, "trunkline_closed").stream().anyMatch(e -> e.args().getFirst().equals(registry.sid)));

        sim.engine = NetEngine.load(new NetLimits(), 1, sim::record, PersistenceTest.copy(sim.engine.save()));
        sim.engine.attachNic(2, "eth0", at(12, 0, 0));
        var again = sim.engine.host(2);
        sim.addressed(again);
        assertEquals(Crypto.toHex(alice.publicKey()),
                new Connection(again).call("op", "info", "domain", "keep.craft").get("pub"));
    }

    @Test
    void theRegistryWorksOnASegmentWithoutARouter() {
        sim.device(NodeKind.REGISTRY, 0, 0, 0);
        var host = sim.computer(1, 1, 0, 0);
        host.configureStatic("eth0", dev.trunkline.core.addr.Cidr.parse("192.168.0.2/24"), null, List.of());
        sim.tick(3);
        assertEquals("ok", sim.ping(host, Ip4.REGISTRY));
        assertEquals("ok", dns(host, "craft", "A").get("rc"));
        assertEquals("192.168.0.2", address(host).toString());
    }

    @Test
    @SuppressWarnings("unchecked")
    void aHelperMayDoWhatTheOwnerNamedAndNothingThatGivesTheDomainAway() {
        var client = client();
        var registry = new Connection(client);
        var helper = Crypto.ed25519KeyPair();
        var key = Crypto.toHex(helper.publicKey());
        assertEquals(true, registry.signed(alice, "register", "acme.craft", "{}").get("ok"));
        assertEquals("denied", registry.signed(helper, "renew", "acme.craft", "{}").get("code"));

        var renewOnly = "{\"delegates\":[{\"pub\":\"" + key + "\",\"renew\":true,\"records\":false}]}";
        assertEquals("denied", registry.signed(mallory, "set-delegates", "acme.craft", renewOnly).get("code"));
        assertEquals(true, registry.signed(alice, "set-delegates", "acme.craft", renewOnly).get("ok"));
        assertEquals(1, ((List<?>) registry.call("op", "info", "domain", "acme.craft").get("delegates")).size());
        assertEquals(true, registry.signed(helper, "renew", "acme.craft", "{}").get("ok"));
        for (var op : List.of("set-records", "transfer", "release", "set-delegates")) {
            var body = op.equals("set-records") ? "{\"serial\":1,\"records\":[]}"
                    : op.equals("transfer") ? "{\"newPub\":\"" + key + "\"}" : "{\"delegates\":[]}";
            assertEquals("denied", registry.signed(helper, op, "acme.craft", body).get("code"), op);
        }

        var records = "{\"delegates\":[{\"pub\":\"" + key + "\",\"records\":true}]}";
        assertEquals(true, registry.signed(alice, "set-delegates", "acme.craft", records).get("ok"));
        assertEquals("denied", registry.signed(helper, "renew", "acme.craft", "{}").get("code"));
        assertEquals(true, registry.signed(helper, "set-records", "acme.craft",
                "{\"serial\":1,\"records\":[]}").get("ok"));

        var many = new StringBuilder("{\"delegates\":[");
        for (int i = 0; i < 5; i++) {
            many.append(i == 0 ? "" : ",").append("{\"pub\":\"")
                    .append(Crypto.toHex(Crypto.ed25519KeyPair().publicKey())).append("\",\"renew\":true}");
        }
        assertEquals("limit", registry.signed(alice, "set-delegates", "acme.craft", many + "]}").get("code"));

        // A transfer takes the helpers away with the old owner.
        assertEquals(true, registry.signed(alice, "transfer", "acme.craft",
                "{\"newPub\":\"" + Crypto.toHex(mallory.publicKey()) + "\"}").get("ok"));
        assertEquals("denied", registry.signed(helper, "set-records", "acme.craft",
                "{\"serial\":2,\"records\":[]}").get("code"));
    }

    /**
     * A computer on a wireless card belongs to the player of the card, never to the access point's owner; one
     * whose player nobody knows registers nothing, and is not the same nobody as another.
     */
    @Test
    void aComputerOnRadioRegistersOnlyForAPlayer() {
        client();
        sim.device(NodeKind.ACCESS_POINT, 10, 1, 0, Map.of("ssid", "w", "owner", "ap-owner"));
        sim.engine.attachWireless(7, "wlan0", sim.engine.newDeviceId(), at(10, 3, 0));
        sim.engine.attachWireless(8, "wlan0", sim.engine.newDeviceId(), at(10, 3, 0), "ann");
        var lost = sim.engine.host(7);
        var held = sim.engine.host(8);
        sim.addressed(lost, held);
        assertEquals("", sim.engine.ownerOfHost(7));
        assertTrue(sim.engine.ownerUnknownOnRadio(7));
        assertEquals("ann", sim.engine.ownerOfHost(8));
        var refused = new Connection(lost).signed(alice, "register", "lost.craft", "{}");
        assertEquals("denied", refused.get("code"));
        assertTrue(String.valueOf(refused.get("message")).startsWith("this computer belongs to no player"));
        assertEquals("denied", provider(new Connection(lost), "lost").get("code"));
        assertEquals(true, provider(new Connection(held), "held").get("ok"));
        // Nor has a computer on a cable which nobody placed: a provider is a player's.
        assertEquals("denied", provider(new Connection(sim.engine.host(2)), "cable").get("code"));
        assertEquals(true, new Connection(held).signed(alice, "register", "held.craft", "{}").get("ok"));
    }

    private Map<String, Object> provider(Connection to, String name) {
        var nonce = to.nonce();
        var body = "{\"id\":\"0123456789abcdef\",\"name\":\"" + name + "\"}";
        var message = "trunkline-provider-v1\nprovider.register\n" + name + "\n" + nonce + "\n" + body;
        return to.call("op", "provider.register", "subject", name, "nonce", nonce, "pub",
                Crypto.toHex(alice.publicKey()), "body", body, "sig", Crypto.toHex(
                        Crypto.ed25519Sign(alice.privateSeed(), message.getBytes(StandardCharsets.UTF_8))));
    }
}
