package dev.trunkline.core.sim;

import static dev.trunkline.core.sim.Sim.address;
import static dev.trunkline.core.sim.Sim.at;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.trunkline.core.engine.NetEngine;
import dev.trunkline.core.engine.NetLimits;
import dev.trunkline.core.graph.Medium;
import dev.trunkline.core.graph.NodeKind;
import dev.trunkline.core.host.HostStack;
import dev.trunkline.core.json.Json;
import dev.trunkline.core.phone.ActiveCall;
import dev.trunkline.core.phone.PhoneConfig;
import dev.trunkline.core.phone.PhoneState;
import dev.trunkline.core.phone.PhoneStatus;
import dev.trunkline.core.registry.RootRegistry;
import dev.trunkline.core.security.Crypto;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Two telephones through routers on the real engine. */
class TelephonyTest {
    private static PhoneState state(Sim sim, int host) {
        return sim.engine.phones().status(host).state();
    }

    private static PhoneStatus status(Sim sim, int host) {
        return sim.engine.phones().status(host);
    }

    /** A computer at x=-2 behind router A and a phone block at x=12 behind router B. */
    private static int[] computerAndBlock(Sim sim) {
        sim.twoRouters();
        sim.device(NodeKind.PHONE, 11, 1, 0);
        int block = sim.engine.phones().hostId(at(11, 1, 0));
        sim.addressed(sim.engine.host(block));
        return new int[] { 1, block };
    }

    @Test
    void aCallAcrossRoutersNeedsBothPeopleBeforeItCarriesVoice() {
        var sim = new Sim();
        var ids = computerAndBlock(sim);
        var phones = sim.engine.phones();
        var seen = new ArrayList<String>();
        phones.observe((host, block, status) -> seen.add(host + " " + block + " " + status.state()));
        var blockAddress = address(sim.engine.host(ids[1]));
        var id = phones.dial(ids[0], "ip:" + blockAddress, false);
        sim.until(() -> state(sim, ids[1]) == PhoneState.RINGING_IN, 40);
        assertTrue(seen.contains(ids[1] + " " + at(11, 1, 0) + " RINGING_IN"), seen.toString());
        assertEquals("ip:" + address(sim.engine.host(1)), status(sim, ids[1]).peer());
        assertTrue(phones.activeCalls().isEmpty());
        assertTrue(phones.answer(ids[1], id));
        sim.until(() -> state(sim, ids[0]) == PhoneState.ACTIVE, 40);
        var calls = phones.activeCalls();
        assertEquals(1, calls.size());
        assertFalse(calls.getFirst().consented(), "a program dialled: no microphone yet");
        assertTrue(phones.status(ids[0]).awaitingConsent());
        assertTrue(phones.confirm(ids[0], id));
        var call = phones.activeCalls().getFirst();
        assertTrue(call.consented());
        var parties = List.of(call.first(), call.second());
        assertTrue(parties.stream().anyMatch(p -> p.hostId() == 1 && p.phone() == null));
        assertTrue(parties.stream().anyMatch(p -> p.hostId() == ids[1] && at(11, 1, 0).equals(p.phone())));
        phones.mute(ids[0], true);
        assertTrue(phones.activeCalls().getFirst().first().muted() || phones.activeCalls().getFirst().second().muted());
        sim.tick(600);
        assertEquals(1, phones.activeCalls().size());
        assertTrue(sim.events(1, "trunkline_phone").stream().anyMatch(e -> e.args().getFirst().equals("active")));

        // The computer turns off: the other side hears it at once, and nothing is left to relay.
        sim.engine.host(1).stop();
        sim.until(() -> state(sim, ids[1]) == PhoneState.ENDED, 20);
        assertEquals("hangup", status(sim, ids[1]).reason());
        assertTrue(phones.activeCalls().isEmpty());
        assertEquals(PhoneState.IDLE, state(sim, 1));
    }

    @Test
    void aCutCableDropsTheCallWithAReason() {
        var sim = new Sim();
        var ids = computerAndBlock(sim);
        var phones = sim.engine.phones();
        var id = phones.dial(ids[0], "ip:" + address(sim.engine.host(ids[1])), true);
        sim.until(() -> state(sim, ids[1]) == PhoneState.RINGING_IN, 40);
        phones.answer(ids[1], id);
        sim.until(() -> phones.activeCalls().size() == 1, 40);
        sim.engine.remove(at(5, 0, 0));
        sim.until(() -> state(sim, ids[0]) == PhoneState.ENDED && state(sim, ids[1]) == PhoneState.ENDED, 420);
        assertNotNull(status(sim, ids[0]).reason());
        assertTrue(phones.activeCalls().isEmpty());
    }

    @Test
    void removingThePhoneBlockEndsItsCall() {
        var sim = new Sim();
        var ids = computerAndBlock(sim);
        var phones = sim.engine.phones();
        var id = phones.dial(ids[0], "ip:" + address(sim.engine.host(ids[1])), true);
        sim.until(() -> state(sim, ids[1]) == PhoneState.RINGING_IN, 40);
        phones.answer(ids[1], id);
        sim.until(() -> phones.activeCalls().size() == 1, 40);
        sim.engine.remove(at(11, 1, 0));
        assertTrue(phones.activeCalls().isEmpty());
        sim.until(() -> state(sim, ids[0]) == PhoneState.ENDED, 420);
    }

    @Test
    void callsGetThroughALossyNetwork() {
        var sim = new Sim();
        var ids = computerAndBlock(sim);
        var phones = sim.engine.phones();
        var blockAddress = address(sim.engine.host(ids[1]));
        sim.engine.faults().loss(0.1).duplicate(0.2).reorder(0.3);
        for (int i = 0; i < 5; i++) {
            var id = phones.dial(ids[0], "ip:" + blockAddress, true);
            sim.until(() -> state(sim, ids[1]) == PhoneState.RINGING_IN, 600);
            phones.answer(ids[1], id);
            sim.until(() -> phones.activeCalls().size() == 1, 600);
            sim.tick(100);
            phones.hangup(ids[0]);
            sim.until(() -> state(sim, ids[1]) != PhoneState.ACTIVE, 700);
            sim.tick(100);
        }
    }

    // ---- an exchange written the way a program would be: a datagram socket on 5060 ----

    private static final class Pbx {
        final Sim sim;
        final HostStack host;
        final int socket;
        final Map<String, String> registered = new LinkedHashMap<>();

        Pbx(Sim sim, HostStack host) {
            this.sim = sim;
            this.host = host;
            this.socket = host.datagramOpen(5060).id();
        }

        void pump() {
            for (var in = host.datagramReceive(socket); in != null; in = host.datagramReceive(socket)) {
                var message = (Map<?, ?>) Json.parse(in.data(), 8192);
                var reply = new LinkedHashMap<String, Object>();
                reply.put("v", 1);
                reply.put("call", message.get("call"));
                reply.put("seq", message.get("seq"));
                if (message.get("m").equals("REGISTER")) {
                    registered.put(((String) message.get("from")).split("@")[0], "ip:" + in.address() + ":" + in.port());
                    reply.put("m", "OK");
                } else if (message.get("m").equals("INVITE")) {
                    var target = registered.get(((String) message.get("to")).split("@")[0]);
                    reply.put("m", target == null ? "ERROR" : "REDIRECT");
                    if (target == null) reply.put("code", "not_found");
                    else reply.put("targets", List.of(target));
                } else {
                    continue;
                }
                host.datagramSend(socket, in.address(), in.port(), Json.writeBytes(reply));
            }
        }

        void run(java.util.function.BooleanSupplier until, int ticks) {
            for (int i = 0; i < ticks && !until.getAsBoolean(); i++) {
                sim.tick(1);
                pump();
            }
            assertTrue(until.getAsBoolean(), sim.events.toString());
        }
    }

    private static void publish(Sim sim, String domain, List<Map<String, Object>> records) {
        var key = Crypto.ed25519KeyPair();
        var registry = sim.engine.registry();
        for (var step : new String[] { "register", "set-records" }) {
            var session = new RootRegistry.Session();
            var nonce = (String) registry.handle(session, Map.of("op", "nonce"), sim.engine.now()).get("nonce");
            var body = step.equals("register") ? "{}" : Json.write(Map.of("serial", 1, "records", records));
            var text = ("trunkline-registry-v1\n" + step + "\n" + domain + "\n" + nonce + "\n" + body)
                    .getBytes(StandardCharsets.UTF_8);
            var reply = registry.handle(session, Map.of("op", step, "domain", domain, "nonce", nonce, "pub",
                    Crypto.toHex(key.publicKey()), "body", body, "sig",
                    Crypto.toHex(Crypto.ed25519Sign(key.privateSeed(), text))), sim.engine.now());
            assertEquals(true, reply.get("ok"), reply.toString());
        }
    }

    @Test
    void phonesRegisterThroughTheRegistrysSrvRecordAndSurviveARestart() {
        var sim = new Sim();
        var ids = computerAndBlock(sim);
        sim.device(NodeKind.REGISTRY, -1, 1, 0);
        var exchange = sim.computer(3, -1, 0, 1);
        sim.addressed(exchange);
        var pbx = new Pbx(sim, exchange);
        publish(sim, "acme.craft", List.of(
                Map.of("n", "_phone._datagram.acme.craft", "t", "SRV", "p", 0, "w", 0, "port", 5060, "d", "pbx.acme.craft"),
                Map.of("n", "pbx.acme.craft", "t", "A", "a", address(exchange).toString())));
        var phones = sim.engine.phones();
        phones.configure(ids[1], new PhoneConfig("200", "acme.craft", null, null, null));
        // The exchange's own computer has a phone too: it must not take the program's port.
        phones.configure(3, new PhoneConfig("300", "acme.craft", null, null, null));
        pbx.run(() -> phones.status(ids[1]).registered() && phones.status(3).registered(), 200);
        assertEquals("ip:" + address(exchange) + ":49152", pbx.registered.get("300").replaceAll(":\\d+$", ":49152"));
        assertFalse(pbx.registered.get("300").endsWith(":5060"));

        var id = phones.dial(ids[0], "200@acme.craft", true);
        pbx.run(() -> state(sim, ids[1]) == PhoneState.RINGING_IN, 200);
        phones.answer(ids[1], id);
        pbx.run(() -> phones.activeCalls().size() == 1, 100);
        phones.hangup(ids[0]);
        sim.tick(10);

        var saved = sim.engine.save();
        var next = new Sim();
        next.engine = NetEngine.load(new NetLimits(), 9, next::record, PersistenceTest.copy(saved));
        next.tick = 0;
        var restored = next.engine.phones();
        int block = restored.hostId(at(11, 1, 0));
        assertEquals("200@acme.craft", restored.config(block).identity());
        next.engine.attachNic(3, "eth0", at(-1, 0, 1));
        var again = new Pbx(next, next.engine.host(3));
        again.run(() -> restored.status(block).registered(), 400);
        assertEquals(List.of("200"), List.copyOf(again.registered.keySet()), "a computer's phone is not saved");
    }

    @Test
    void anUnconfiguredComputerHasNoPhoneAndCannotBeRung() {
        var sim = new Sim();
        var ids = computerAndBlock(sim);
        var phones = sim.engine.phones();
        assertEquals(PhoneState.IDLE, state(sim, 1));
        phones.dial(ids[1], "ip:" + address(sim.engine.host(1)), true);
        sim.until(() -> state(sim, ids[1]) == PhoneState.ENDED, 400);
        assertEquals("timeout", status(sim, ids[1]).reason());
        Sim.expectCode("invalid", () -> phones.dial(ids[1], "100", true));
        Sim.expectCode("not_found", () -> phones.hostId(at(0, 0, 0)));
    }

    @Test
    void aComputerCannotBorrowAPhoneBlocksInterface() {
        var sim = new Sim();
        computerAndBlock(sim);
        Sim.expectCode("invalid", () -> sim.engine.attachNic(1, "eth1", at(11, 1, 0)));
        sim.cable(Medium.COPPER, 20, 21, 0, 0);
    }
}
