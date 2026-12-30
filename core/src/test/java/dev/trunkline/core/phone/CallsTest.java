package dev.trunkline.core.phone;

import static dev.trunkline.core.phone.PhoneState.ACTIVE;
import static dev.trunkline.core.phone.PhoneState.BUSY;
import static dev.trunkline.core.phone.PhoneState.ENDED;
import static dev.trunkline.core.phone.PhoneState.RINGING_IN;
import static dev.trunkline.core.phone.PhoneState.RINGING_OUT;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.trunkline.core.addr.Ip4;
import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.json.Json;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;

/** Several calls on one phone (docs/protocols/phone.md). */
class CallsTest {
    private final PhoneNet net = new PhoneNet(11);
    private final PhoneNet.Phone a = net.phone("10.0.0.1");
    private final PhoneNet.Phone b = net.phone("10.0.0.2");
    private final PhoneNet.Phone c = net.phone("10.0.0.3");
    private final PhoneNet.Phone d = net.phone("10.0.0.4");

    private void until(BooleanSupplier condition, String what) {
        for (int i = 0; i < 1500 && !condition.getAsBoolean(); i++) net.tick(1);
        assertTrue(condition.getAsBoolean(), what);
    }

    private static CallInfo call(PhoneNet.Phone phone, String id) {
        return phone.endpoint.calls().stream().filter(i -> i.callId().equals(id)).findFirst().orElse(null);
    }

    /** Whether this phone would carry audio on that call. */
    private static boolean open(PhoneNet.Phone phone, String id) {
        return phone.endpoint.legs().stream()
                .anyMatch(l -> l.callId().equals(id) && l.consented() && !l.held() && l.ready());
    }

    private String talk(PhoneNet.Phone from, PhoneNet.Phone to) {
        var id = from.dialIp(to);
        until(() -> call(to, id) != null, "rings");
        assertTrue(to.endpoint.answer(id));
        until(() -> call(from, id).state() == ACTIVE, "answered");
        return id;
    }

    private static CallOffer offer(PhoneNet.Phone phone) {
        return phone.endpoint.offers().isEmpty() ? null : phone.endpoint.offers().getFirst();
    }

    private void send(Ip4 from, PhoneNet.Phone to, String method, String call, long seq, Object... extra) {
        var out = new LinkedHashMap<String, Object>();
        out.put("v", 1L);
        out.put("m", method);
        out.put("call", call);
        out.put("seq", seq);
        for (int i = 0; i + 1 < extra.length; i += 2) out.put((String) extra[i], extra[i + 1]);
        net.send(from, 5060, to.address, 5060, Json.writeBytes(out));
        net.tick(3);
    }

    @Test
    void holdSilencesBothWaysAndOnlyTheHolderResumes() {
        var id = talk(a, b);
        assertTrue(a.endpoint.hold(id));
        assertFalse(open(a, id));
        until(() -> call(b, id).heldByPeer(), "told");
        assertFalse(open(b, id));
        assertFalse(b.endpoint.resume(id), "b did not hold it");
        assertTrue(b.endpoint.hold(id));
        assertTrue(a.endpoint.resume(id));
        net.tick(5);
        assertFalse(open(a, id), "b still holds it");
        assertFalse(open(b, id));
        assertTrue(b.endpoint.resume(id));
        until(() -> open(a, id) && open(b, id), "both resumed");
    }

    @Test
    void aSecondCallerWaitsSilentlyAndTheTwoCanBeSwapped() {
        var ab = talk(a, b);
        var cb = c.dialIp(b);
        until(() -> c.state() == RINGING_OUT, "the caller sees ringing");
        assertTrue(call(b, cb).waiting());
        assertEquals(ACTIVE, b.state(), "the status stays with the call in front");
        assertEquals(1, b.endpoint.legs().size());
        assertEquals(0, c.endpoint.legs().size());
        d.dialIp(b);
        until(() -> d.state() == BUSY, "a third is busy");

        assertTrue(b.endpoint.answer(cb, AnswerMode.HOLD_CURRENT));
        until(() -> c.state() == ACTIVE && call(a, ab).heldByPeer(), "answered and held");
        assertFalse(open(b, ab));
        assertTrue(open(b, cb));
        assertTrue(b.endpoint.swap());
        until(() -> open(a, ab) && call(c, cb).heldByPeer(), "swapped");
        assertFalse(open(b, cb));
        assertEquals(ab, b.endpoint.status().callId());
        b.endpoint.hangup();
        assertEquals(cb, b.endpoint.status().callId());
        assertTrue(call(b, cb).held(), "nothing is resumed by itself");

        net.tick(3);
        a.dialIp(b);
        until(() -> b.endpoint.calls().size() == 2, "waits behind a held call");
        var second = b.endpoint.calls().stream().filter(CallInfo::waiting).findFirst().orElseThrow().callId();
        assertTrue(b.endpoint.answer(second, AnswerMode.END_CURRENT));
        until(() -> c.state() == ENDED && a.state() == ACTIVE, "ended and answered");
        assertEquals(1, b.endpoint.calls().size());
    }

    @Test
    void aBlindTransferIsConnectedByTheOtherSideOrComesBack() {
        var ab = talk(a, b);
        assertTrue(b.endpoint.transfer(ab, "ip:10.0.0.3"));
        until(() -> offer(a) != null, "offered");
        assertEquals("ip:10.0.0.3", offer(a).to());
        assertTrue(a.endpoint.calls().size() == 1 && c.endpoint.calls().isEmpty(), "nothing is dialled yet");

        // Stay.
        assertTrue(a.endpoint.refuseOffer(offer(a).offerId()));
        until(() -> "refused".equals(call(b, ab).transfer()), "refused");
        assertTrue(call(b, ab).held());
        assertTrue(b.endpoint.resume(ab));
        until(() -> open(a, ab) && open(b, ab), "back");

        // Connect to a number which declines: the original call returns.
        assertTrue(b.endpoint.transfer(ab, "ip:10.0.0.3"));
        until(() -> offer(a) != null, "offered");
        var failing = a.endpoint.connect(offer(a).offerId());
        assertNotNull(failing);
        assertFalse(open(a, ab));
        until(() -> c.state() == RINGING_IN, "rings");
        c.endpoint.hangup();
        until(() -> "refused".equals(call(b, ab).transfer()), "came back");
        assertFalse(call(a, ab).held(), "the hold that Connect caused is gone");
        assertTrue(b.endpoint.resume(ab));
        until(() -> open(a, ab), "talking again");

        assertTrue(b.endpoint.transfer(ab, "ip:10.0.0.3"));
        until(() -> offer(a) != null, "offered");
        var ac = a.endpoint.connect(offer(a).offerId());
        until(() -> c.state() == RINGING_IN, "rings");
        assertTrue(c.endpoint.offers().isEmpty(), "a blind transfer is an ordinary call");
        assertTrue(call(b, ab).held(), "the original call stays until connected");
        assertTrue(c.answer());
        until(() -> b.endpoint.calls().isEmpty() && a.endpoint.calls().size() == 1, "B is out");
        assertEquals("transferred", b.reason());
        assertTrue(open(a, ac));
        assertTrue(open(c, ac));
    }

    @Test
    void afterTalkingTheThirdPartyConnectsWithASingleUseTicket() {
        var ab = talk(a, b);
        assertTrue(b.endpoint.hold(ab));
        var bc = talk(b, c);
        assertTrue(b.endpoint.transferTo(ab, bc));
        until(() -> offer(a) != null, "offered");
        var ac = a.endpoint.connect(offer(a).offerId());
        until(() -> offer(c) != null, "handover offered");
        assertEquals(CallOffer.Kind.HANDOVER, offer(c).kind());
        assertEquals("ip:10.0.0.2", offer(c).by());
        assertEquals("ip:10.0.0.1", offer(c).to());
        assertFalse(open(c, bc), "held while waiting");
        assertEquals(2, c.endpoint.calls().size());
        assertEquals(ac, c.endpoint.connect(offer(c).offerId()));
        until(() -> b.endpoint.calls().isEmpty() && a.endpoint.calls().size() == 1, "B is out");
        until(() -> open(a, ac) && open(c, ac), "A and C talk");
        assertEquals(1, c.endpoint.calls().size());

        // The same ticket again, from somebody else: an ordinary call.
        var ticket = net.log.stream().filter(s -> s.method().equals("INVITE") && s.text().contains("\"ticket\""))
                .map(s -> ((Map<?, ?>) Json.parse(s.text().getBytes(StandardCharsets.UTF_8), 8192)).get("ticket"))
                .findFirst().orElseThrow();
        send(d.address, c, "INVITE", "aaaaaaaa-1", 1, "from", "ip:10.0.0.4", "to", "ip:10.0.0.3", "ticket", ticket);
        assertTrue(call(c, "aaaaaaaa-1").waiting());
        assertNull(offer(c));
    }

    @Test
    void aForeignTicketIsAnOrdinaryCall() {
        var bc = talk(b, c);
        send(d.address, c, "INVITE", "bbbbbbbb-1", 1, "from", "ip:10.0.0.4", "to", "ip:10.0.0.3", "ticket",
                "00112233445566778899aabbccddeeff");
        assertTrue(call(c, "bbbbbbbb-1").waiting());
        assertNull(offer(c));
        assertTrue(open(c, bc));
    }

    @Test
    void messagesFromOtherAddressesChangeNothing() {
        var ab = talk(a, b);
        send(d.address, a, "UPDATE", ab, 500, "held", true, "members",
                List.of(Map.of("name", "evil", "verified", true)), "expect", "00112233445566778899aabbccddeeff",
                "from", "x");
        send(d.address, a, "REFER", ab, 501, "offer", "cccccccc-1", "to", "ip:10.0.0.4");
        send(d.address, a, "BYE", ab, 502);
        assertEquals(ACTIVE, a.state());
        assertTrue(open(a, ab));
        assertFalse(call(a, ab).conference());
        assertNull(offer(a));

        assertTrue(b.endpoint.transfer(ab, "ip:10.0.0.3"));
        var refer = b.endpoint.calls().getFirst();
        until(() -> offer(a) != null, "offered");
        send(d.address, b, "REFERRED", ab, 503, "offer", offer(a).offerId(), "state", "connected");
        assertEquals(1, b.endpoint.calls().size());
        assertEquals(refer.callId(), b.endpoint.status().callId());
    }

    @Test
    void holdAndTransferSurviveLostAndRepeatedPackets() {
        var ab = talk(a, b);
        net.loss = 0.3;
        net.duplicate = 0.3;
        net.jitter = 6;
        a.endpoint.hold(ab);
        a.endpoint.resume(ab);
        a.endpoint.hold(ab);
        until(() -> call(b, ab).heldByPeer(), "held");
        net.tick(200);
        assertTrue(call(b, ab).heldByPeer(), "late copies of the resume change nothing");
        a.endpoint.resume(ab);
        until(() -> open(a, ab) && open(b, ab), "resumed");
        assertTrue(b.endpoint.transfer(ab, "ip:10.0.0.3"));
        until(() -> offer(a) != null, "offered");
        var ac = a.endpoint.connect(offer(a).offerId());
        until(() -> c.state() == RINGING_IN, "rings");
        c.answer();
        until(() -> b.endpoint.calls().isEmpty() && a.endpoint.calls().size() == 1 && open(a, ac), "done");
        assertEquals(1, a.offers.size(), "one question for one request");
    }

    @Test
    void aConferenceAnnouncesItsMembersAndEndsWithItsHost() {
        var ab = talk(a, b);
        a.endpoint.hold(ab);
        var ac = talk(a, c);
        assertTrue(a.endpoint.conference());
        assertFalse(open(a, ab), "announced first");
        assertFalse(open(a, ac));
        until(() -> !b.announced.isEmpty() && !c.announced.isEmpty(), "members told");
        assertFalse(open(a, ab));
        net.tick(PhoneEndpoint.ANNOUNCE_TICKS + 3);
        assertTrue(open(a, ab) && open(a, ac));
        assertEquals("ip:10.0.0.3", call(b, ab).members().getFirst().name());
        assertTrue(call(b, ab).conference());
        assertFalse(call(b, ab).hosting());

        var ad = a.endpoint.invite("ip:10.0.0.4");
        until(() -> d.state() == RINGING_IN, "rings");
        assertTrue(open(a, ab), "the others keep talking while it rings");
        d.answer();
        until(() -> call(a, ad).state() == ACTIVE, "answered");
        assertFalse(open(a, ad), "the newcomer is announced first");
        until(() -> open(a, ad), "then heard");
        assertEquals(2, call(b, ab).members().size());

        // A member cannot name members to the host.
        send(b.address, a, "UPDATE", ab, 900, "members", List.of());
        assertEquals(3, a.endpoint.calls().size());
        assertTrue(call(a, ab).conference());

        assertTrue(a.endpoint.removeMember(ad));
        until(() -> d.state() == ENDED && call(b, ab).members().size() == 1, "removed");
        a.endpoint.hangup();
        until(() -> b.state() == ENDED && c.state() == ENDED, "ended for all");
        assertTrue(a.endpoint.calls().isEmpty());
    }

    @Test
    void aMemberWithAnInvitationStillRingingIsShownTheHostsMembers() {
        var ab = talk(a, b);
        b.endpoint.invite("ip:10.0.0.3");
        until(() -> c.state() == RINGING_IN, "rings");
        a.endpoint.invite("ip:10.0.0.4");
        until(() -> d.state() == RINGING_IN, "rings");
        d.answer();
        until(() -> call(b, ab).members().size() == 1, "B is told about D");
        assertEquals("ip:10.0.0.4", call(b, ab).members().getFirst().name());
        assertEquals(1, b.endpoint.calls().size(), "B's own invitation is taken back");
        until(() -> c.state() == ENDED, "and stops ringing");
        assertThrows(NetException.class, () -> b.endpoint.invite("ip:10.0.0.3"), "a guest hosts nothing");
    }

    @Test
    void anUnprovedPeerCannotPutAVerifiedNameOnTheScreen() {
        var ab = talk(a, b);
        send(a.address, b, "UPDATE", ab, 900, "members", List.of(Map.of("name", "mom@home.craft", "verified", true)));
        assertEquals(List.of(new CallInfo.Member("mom@home.craft", false)), call(b, ab).members());
    }

    @Test
    void anInvitationCrossingTheInviteesOwnCallStillEndsInTheConference() {
        var ab = talk(a, b);
        String mine = null;
        String theirs = null;
        // Call ids are random: try until the invitee's is the smaller one, which is the one that survives.
        for (int i = 0; i < 40; i++) {
            theirs = c.dialIp(a);
            mine = a.endpoint.invite("ip:10.0.0.3");
            if (theirs.compareTo(mine) < 0) break;
            a.endpoint.hangup(mine);
            c.endpoint.hangup(theirs);
            net.tick(400);
        }
        assertTrue(theirs.compareTo(mine) < 0);
        var survivor = theirs;
        until(() -> c.state() == ACTIVE && call(a, survivor) != null, "answered");
        assertTrue(call(a, survivor).hosting(), "C joined");
        assertTrue(call(a, ab).hosting());
        until(() -> open(a, ab) && open(a, survivor), "heard after the announcement");
        assertEquals("ip:10.0.0.3", call(b, ab).members().getFirst().name());
    }

    /** An exchange which says what a test tells it to, about the last INVITE it saw. */
    private final class Scripted implements PhoneNet.Server {
        final Ip4 address = Ip4.parse("10.0.0.53");
        final List<Map<?, ?>> seen = new ArrayList<>();
        Map<?, ?> invite;
        int port;

        Scripted() {
            net.serve(address, this);
        }

        @Override
        public void receive(Ip4 from, int fromPort, Map<?, ?> message) {
            seen.add(message);
            if ("INVITE".equals(message.get("m"))) {
                invite = message;
                port = fromPort;
            } else if ("REGISTER".equals(message.get("m"))) {
                reply(from, message, "OK", "expires", 120, "features", message.get("features"));
            } else if ("DIGIT".equals(message.get("m"))) {
                reply(from, message, "OK", "re", "DIGIT");
            }
        }

        private void reply(Ip4 to, Map<?, ?> request, String method, Object... extra) {
            var out = new LinkedHashMap<String, Object>();
            out.put("v", 1L);
            out.put("m", method);
            out.put("call", request.get("call"));
            out.put("seq", request.get("seq"));
            for (int i = 0; i + 1 < extra.length; i += 2) {
                if (extra[i + 1] != null) out.put((String) extra[i], extra[i + 1]);
            }
            net.send(address, 5060, to, 5060, Json.writeBytes(out));
            net.tick(3);
        }

        void say(String method, Object... extra) {
            reply(a.address, invite, method, extra);
        }
    }

    private Scripted exchange() {
        var exchange = new Scripted();
        a.endpoint.configure(new PhoneConfig("100", null, "10.0.0.53", null, null));
        net.tick(3);
        return exchange;
    }

    @Test
    void aQueueAndAMenuAreShownAndAnswered() {
        var exchange = exchange();
        var id = a.dial("500");
        net.tick(3);
        exchange.say("MENU", "text", "Trunk shop", "options", List.of(Map.of("d", "1", "label", "Sales")));
        assertEquals("Sales", call(a, id).menu().options().getFirst().label());
        assertFalse(a.endpoint.digit(id, "7"));
        assertTrue(a.endpoint.digit(id, "1"));
        net.tick(3);
        assertTrue(exchange.seen.stream().anyMatch(m -> "DIGIT".equals(m.get("m")) && "1".equals(m.get("d"))));
        // Queued for longer than a ring would last, as long as it keeps saying so.
        for (int i = 0; i < 15; i++) {
            exchange.say("QUEUED", "position", 2, "text", "All busy");
            net.tick(100);
        }
        assertEquals(new CallInfo.Queued(2, "All busy"), call(a, id).queued());
        assertNull(call(a, id).menu());
        exchange.say("REDIRECT", "targets", List.of("ip:10.0.0.2"));
        until(() -> b.state() == RINGING_IN, "through");
        assertNull(call(a, id).queued());
    }

    @Test
    void aForwardIsAskedForAtRegistration() {
        var exchange = exchange();
        assertNull(a.endpoint.confirmedForward());
        a.endpoint.setForward(new Forward("200", true));
        net.tick(5);
        assertEquals(new Forward("200", true), a.endpoint.confirmedForward());
        assertTrue(exchange.seen.stream().anyMatch(m -> "REGISTER".equals(m.get("m")) && m.get("features") != null));
    }

    @Test
    void onlyTheIntroducingExchangeMayMoveARingingCallAndOnlyBeforeAnAnswer() {
        var exchange = exchange();
        var id = a.dial("600");
        net.tick(3);
        exchange.say("REDIRECT", "targets", List.of("ip:10.0.0.2"));
        until(() -> b.state() == RINGING_IN, "rings");

        // Somebody who did not introduce the call.
        send(d.address, a, "REDIRECT", id, 1, "pickup", true, "targets", List.of("ip:10.0.0.4"));
        assertEquals(RINGING_IN, b.state());
        assertTrue(d.endpoint.calls().isEmpty());

        exchange.say("REDIRECT", "pickup", true, "targets", List.of("ip:10.0.0.3"));
        until(() -> c.state() == RINGING_IN && b.state() == ENDED, "picked up");
        exchange.say("REDIRECT", "pickup", true, "targets", List.of("ip:10.0.0.4"));
        assertTrue(d.endpoint.calls().isEmpty(), "only once");
        c.answer();
        until(() -> a.state() == ACTIVE, "answered");

        // Late redirects from a hostile exchange change nothing.
        exchange.say("REDIRECT", "pickup", true, "targets", List.of("ip:10.0.0.4"));
        exchange.say("REDIRECT", "targets", List.of("ip:10.0.0.4"));
        net.tick(20);
        assertEquals(ACTIVE, a.state());
        assertEquals(c.address, a.endpoint.status().peerAddress());
        assertTrue(d.endpoint.calls().isEmpty());
    }

    @Test
    void faxDatagramsGoToTheirListener() {
        send(d.address, a, "FAX", "dddddddd-1", 1, "from", "100");
        send(d.address, a, "OK", "dddddddd-1", 1, "re", "FAX", "port", 5062);
        send(d.address, a, "OK", "dddddddd-1", 1, "re", "RECEIPT", "id-token", "t");
        assertEquals(3, a.faxes.size());
        assertTrue(a.endpoint.calls().isEmpty());
    }

    @Test
    void aFilteredCallerIsOnlyToldUnavailableAndNothingRings() {
        b.screen = (kind, from, verified) -> false;
        var id = a.dialIp(b);
        until(() -> a.endpoint.calls().isEmpty(), "refused");
        assertEquals("unavailable", a.endpoint.status().reason());
        assertTrue(b.endpoint.calls().isEmpty(), "nothing rang");
        assertNull(call(b, id));
    }
}
