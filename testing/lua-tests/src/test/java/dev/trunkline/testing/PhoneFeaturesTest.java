package dev.trunkline.testing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.trunkline.core.fax.FaxDocument;
import dev.trunkline.core.fax.FaxInbox;
import dev.trunkline.core.fax.FaxResult;
import dev.trunkline.core.fax.ReceivedFax;
import dev.trunkline.core.graph.NodeKind;
import dev.trunkline.core.graph.NodePos;
import dev.trunkline.core.phone.AnswerMode;
import dev.trunkline.core.phone.CallFilter;
import dev.trunkline.core.phone.CallInfo;
import dev.trunkline.core.phone.Forward;
import dev.trunkline.core.phone.PhoneConfig;
import dev.trunkline.core.phone.PhoneMessage;
import dev.trunkline.core.phone.PhoneReply;
import dev.trunkline.core.phone.PhoneState;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;

/**
 * The mod's own telephones against the shipped {@code pbxd} on one exchange without a certificate: queue, menu,
 * group pick-up, a forward the phone asks for, a waiting call, a blocked text and fax, and a fax nobody signs for.
 */
class PhoneFeaturesTest {
    private NetworkWorld net;
    private final List<PhoneMessage> inbox = new ArrayList<>();

    private void until(String what, BooleanSupplier done) {
        try {
            net.lua.runUntil(done, Duration.ofSeconds(60));
        } catch (AssertionError e) {
            var out = new StringBuilder(what);
            for (var host : hosts) out.append("\n  ").append(net.engine.phones().calls(host));
            throw new AssertionError(out.toString(), e);
        }
    }

    private final List<Integer> hosts = new ArrayList<>();

    private int telephone(NodePos at, String number, String exchange) {
        net.device(at, NodeKind.PHONE);
        int host = net.engine.phones().hostId(at);
        configure(host, number, exchange);
        hosts.add(host);
        return host;
    }

    private void configure(int host, String number, String exchange) {
        net.engine.phones().configure(host, new PhoneConfig(number, "acme.craft", exchange, "u" + number,
                ("u" + number + "-pw").getBytes(StandardCharsets.UTF_8)));
    }

    private CallInfo call(int host, PhoneState state) {
        return net.engine.phones().calls(host).stream().filter(c -> c.state() == state).findFirst().orElse(null);
    }

    private void rings(int host) {
        until(host + " never rang", () -> call(host, PhoneState.RINGING_IN) != null);
    }

    private void talk(int from, int to, String target) {
        net.engine.phones().dial(from, target, true);
        rings(to);
        assertTrue(net.engine.phones().answer(to, call(to, PhoneState.RINGING_IN).callId()));
        until("not connected", () -> call(from, PhoneState.ACTIVE) != null);
    }

    private void idle() {
        hosts.forEach(net.engine.phones()::hangupAll);
        until("calls left over", () -> hosts.stream().allMatch(h -> net.engine.phones().calls(h).isEmpty()));
    }

    private static final class Tray implements FaxInbox {
        final List<ReceivedFax> faxes = new ArrayList<>();

        @Override
        public String admit(String from, boolean verified) {
            return null;
        }

        @Override
        public String stored(String from, String id) {
            return faxes.stream().filter(f -> f.id().equals(id)).map(f -> f.document().hash()).findFirst().orElse(null);
        }

        @Override
        public boolean store(ReceivedFax fax) {
            return faxes.add(fax);
        }
    }

    @Test
    void featuresOfARealExchange() {
        try (var world = new NetworkWorld(new dev.trunkline.core.engine.NetLimits(), LuaWorld.exampleRom())) {
            net = world;
            run();
        }
    }

    private void run() {
        var router = NetworkWorld.at(0, 0, 0);
        net.device(router, NodeKind.ROUTER);
        for (var x = 1; x <= 8; x++) net.cable(NetworkWorld.at(x, 0, 0));
        var pbx = net.computer(4, NetworkWorld.at(1, 0, 1));
        var gateway = net.engine.router(router).ports().get(5).config().address().address().toString();
        var subnet = gateway.substring(0, gateway.lastIndexOf('.') + 1);
        var exchange = subnet + "5";
        pbx.run(("""
                assert(trunkline.configure('eth0', {mode='static', address='%s/24', gateway='%s'}))
                shell.run('pbxd', 'init', 'acme.craft', '--signup', 'off', '--cert', 'off')
                local pbx = require('pbx.server')
                local config = assert(pbx.normalise(textutils.unserialise(require('trunkline.store').read('/etc/pbxd.cfg'))))
                local function ask(prompt) return (prompt:match('for (.+): ')) .. '-pw' end
                for line in ([[add 200 u200; add 201 u201; add 202 u202; add 203 u203; group 600 201 202;
                    queue 700 Desk 201; menu 800 1 201 Sales]]):gmatch('[^;]+') do
                  local argv = {} for word in line:gmatch('%%S+') do argv[#argv + 1] = word end
                  assert(pbx.admin(config, argv, ask))
                end
                local h = fs.open('/etc/pbxd.cfg', 'w') h.write(textutils.serialise(config)) h.close()
                shell.run('pbxd')
                """).formatted(exchange, gateway));
        pbx.computer().turnOn();
        until("no exchange", () -> net.engine.host(4).listening(5060));

        var phones = net.engine.phones();
        int a = telephone(NetworkWorld.at(2, 0, 1), "200", exchange);
        int b = telephone(NetworkWorld.at(3, 0, 1), "201", exchange);
        int c = telephone(NetworkWorld.at(4, 0, 1), "202", exchange);
        int d = telephone(NetworkWorld.at(5, 0, 1), "203", exchange);
        phones.receiveMessages(a, m -> { });
        phones.receiveMessages(b, inbox::add);
        until("not registered", () -> hosts.stream().allMatch(h -> phones.status(h).registered()));

        // A second call waits on a phone already talking; answering it holds the first.
        talk(d, b, "201");
        phones.dial(c, "201", true);
        until("not waiting", () -> phones.calls(b).stream().anyMatch(CallInfo::waiting));
        var waiting = phones.calls(b).stream().filter(CallInfo::waiting).findFirst().orElseThrow();
        assertTrue(phones.answer(b, waiting.callId(), AnswerMode.HOLD_CURRENT));
        until("first not held", () -> phones.calls(b).size() == 2
                && phones.calls(b).stream().filter(CallInfo::held).count() == 1
                && phones.calls(d).getFirst().heldByPeer());
        idle();

        // The queue says where the caller is while its only member is busy, then rings it.
        talk(d, b, "201");
        phones.dial(a, "700", true);
        until("no queue position", () -> !phones.calls(a).isEmpty() && phones.calls(a).getFirst().queued() != null);
        assertEquals(1, phones.calls(a).getFirst().queued().position());
        phones.hangup(d);
        rings(b);
        idle();

        // A menu is shown, and the digit pressed decides who rings.
        phones.dial(a, "800", true);
        until("no menu", () -> !phones.calls(a).isEmpty() && phones.calls(a).getFirst().menu() != null);
        var menu = phones.calls(a).getFirst().menu();
        assertEquals("1", menu.options().getFirst().digit());
        assertEquals("Sales", menu.options().getFirst().label());
        assertTrue(phones.digit(a, phones.calls(a).getFirst().callId(), "1"));
        rings(b);
        idle();

        // A group member picks up the call which is ringing a colleague.
        phones.dial(a, "600", true);
        rings(b);
        phones.dial(c, "*8600", true);
        until("not picked up", () -> call(c, PhoneState.RINGING_IN) != null
                && call(c, PhoneState.RINGING_IN).peer().contains("200"));
        assertTrue(phones.answer(c, call(c, PhoneState.RINGING_IN).callId(), AnswerMode.END_CURRENT));
        until("caller not moved", () -> call(a, PhoneState.ACTIVE) != null && phones.calls(b).isEmpty());
        idle();

        // A forward the phone asks for at registration is carried out by the exchange.
        phones.setForward(b, new Forward("202", true));
        until("not confirmed", () -> phones.confirmedForward(b) != null);
        phones.dial(a, "201", true);
        rings(c);
        assertTrue(phones.calls(b).isEmpty(), "the forwarding phone rang");
        idle();
        phones.setForward(b, null);
        until("not cleared", () -> phones.confirmedForward(b) == null);

        // A blocked text: the sender sees it delivered, and the exchange does not keep it for later.
        phones.screen(b, (kind, from, verified) -> kind != CallFilter.Kind.TEXT);
        var replies = new ArrayList<PhoneReply>();
        phones.sendMessage(a, UUID.randomUUID().toString(), "201", "unwanted", 1, replies::add);
        until("no answer to the text", () -> !replies.isEmpty());
        assertEquals("delivered", replies.getFirst().state());
        assertTrue(inbox.isEmpty(), "a blocked text reached the phone");
        // Unblocked and registering again, the phone is given what waits for it: only the new one.
        phones.screen(b, null);
        phones.configure(b, null);
        configure(b, "201", exchange);
        phones.receiveMessages(b, inbox::add);
        until("not back", () -> phones.status(b).registered());
        phones.sendMessage(a, UUID.randomUUID().toString(), "201", "wanted", 2, replies::add);
        until("no text", () -> !inbox.isEmpty());
        for (var i = 0; i < 100; i++) net.lua.step();
        assertEquals(List.of("wanted"), inbox.stream().map(PhoneMessage::text).toList());

        // A fax with nobody to sign for it arrives, and says so; a blocked one is only "unavailable".
        var tray = new Tray();
        assertTrue(net.engine.faxes().attach(a, new Tray()));
        assertTrue(net.engine.faxes().attach(b, tray));
        var results = new ArrayList<FaxResult>();
        var document = new FaxDocument("Note", List.of("one"));
        net.engine.faxes().send(a, UUID.randomUUID().toString(), "201", document, 3, results::add);
        until("no fax result", () -> !results.isEmpty());
        assertEquals(null, results.getFirst().error());
        assertFalse(results.getFirst().receipt(), "a receipt without a certificate");
        assertEquals(1, tray.faxes.size());
        assertFalse(tray.faxes.getFirst().verified());
        phones.screen(b, (kind, from, verified) -> kind != CallFilter.Kind.FAX);
        net.engine.faxes().send(a, UUID.randomUUID().toString(), "201", document, 4, results::add);
        until("no result for the blocked fax", () -> results.size() == 2);
        assertEquals("unavailable", results.get(1).error());
        assertEquals(1, tray.faxes.size());
    }
}
