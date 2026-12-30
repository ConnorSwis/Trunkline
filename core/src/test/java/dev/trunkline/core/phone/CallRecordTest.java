package dev.trunkline.core.phone;

import static dev.trunkline.core.phone.PhoneState.ACTIVE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;

/** What a phone tells its exchange about a call, and the SIM fields of registration. */
class CallRecordTest {
    private final PhoneNet net = new PhoneNet(23);
    private final PhoneNet.Exchange exchange = net.new Exchange("10.0.0.53");
    private final PhoneNet.Phone a = net.phone("10.0.0.1");
    private final PhoneNet.Phone b = net.phone("10.0.0.2");
    private final PhoneNet.Phone c = net.phone("10.0.0.3");

    private void register() {
        exchange.open = true;
        exchange.records = true;
        a.endpoint.configure(config("100"));
        b.endpoint.configure(config("101"));
        c.endpoint.configure(config("102"));
        until(() -> a.endpoint.status().registered() && b.endpoint.status().registered()
                && c.endpoint.status().registered(), "registered");
    }

    private static PhoneConfig config(String number) {
        return new PhoneConfig(number, null, "10.0.0.53", null, null);
    }

    private void until(BooleanSupplier condition, String what) {
        for (int i = 0; i < 1500 && !condition.getAsBoolean(); i++) net.tick(1);
        assertTrue(condition.getAsBoolean(), what);
    }

    private String call(PhoneNet.Phone from, String number, PhoneNet.Phone to) {
        var id = from.dial(number);
        until(() -> to.endpoint.status().callId() != null && id.equals(to.endpoint.status().callId())
                || to.endpoint.calls().stream().anyMatch(i -> i.callId().equals(id)), "rings");
        assertTrue(to.endpoint.answer(id));
        until(() -> from.endpoint.calls().stream().anyMatch(i -> i.callId().equals(id) && i.state() == ACTIVE),
                "answered");
        return id;
    }

    private List<Map<?, ?>> records(String call, String side) {
        return exchange.callRecords.stream().filter(m -> call.equals(m.get("call")) && side.equals(m.get("side")))
                .toList();
    }

    private Map<?, ?> ended(String call, String side) {
        return records(call, side).stream().filter(m -> "ended".equals(m.get("state"))).findFirst().orElse(null);
    }

    private static long seconds(Map<?, ?> record, String key) {
        return ((Number) record.get(key)).longValue();
    }

    private static void near(long expected, long actual, String what) {
        assertTrue(Math.abs(expected - actual) <= 1, what + ": " + actual + " instead of " + expected);
    }

    @Test
    void talkTimeLeavesOutHoldAndBothSidesReport() {
        register();
        var id = call(a, "101", b);
        net.tick(200);
        assertTrue(a.endpoint.hold(id));
        net.tick(100);
        assertTrue(a.endpoint.resume(id));
        net.tick(100);
        a.endpoint.hangup();
        net.tick(20);
        for (var side : List.of("out", "in")) {
            var last = ended(id, side);
            assertNotNull(last, side);
            near(15, seconds(last, "talk"), side + " talk");
            near(5, seconds(last, "held"), side + " held");
            assertEquals("hangup", last.get("reason"));
            assertEquals("answered", records(id, side).getFirst().get("state"));
        }
        assertEquals("101", ended(id, "out").get("peer"));
        assertEquals("100", ended(id, "out").get("from"));
        assertNull(ended(id, "out").get("conference"));
    }

    @Test
    void aRunningCallIsReportedEveryMinute() {
        register();
        var id = call(a, "101", b);
        net.tick(2 * PhoneEndpoint.RECORD_TICKS + 40);
        assertEquals(2, records(id, "out").stream().filter(m -> "up".equals(m.get("state"))).count());
    }

    @Test
    void aDirectCallHasNoRecord() {
        register();
        var id = a.dialIp(b);
        until(() -> b.endpoint.status().callId() != null, "rings");
        assertTrue(b.answer());
        net.tick(100);
        a.endpoint.hangup();
        net.tick(20);
        assertTrue(exchange.callRecords.isEmpty());
    }

    @Test
    void anExchangeWhichKeepsNoneIsToldNothing() {
        exchange.open = true;
        a.endpoint.configure(config("100"));
        b.endpoint.configure(config("101"));
        until(() -> a.endpoint.status().registered() && b.endpoint.status().registered(), "registered");
        call(a, "101", b);
        net.tick(PhoneEndpoint.RECORD_TICKS + 20);
        assertTrue(exchange.callRecords.isEmpty());
    }

    @Test
    void aRefusedRecordIsNotSentAgain() {
        register();
        exchange.refuseRecords = true;
        var id = call(a, "101", b);
        net.tick(PhoneEndpoint.RECORD_TICKS + 40);
        a.endpoint.hangup();
        net.tick(20);
        assertEquals(1, records(id, "out").size());
    }

    @Test
    void aTransferEndsTheLegAndTheNewOneNamesIt() {
        register();
        var first = call(a, "101", b);
        assertTrue(a.endpoint.transfer(first, "102"));
        until(() -> !b.endpoint.offers().isEmpty(), "asked to connect");
        var next = b.endpoint.connect(b.endpoint.offers().getFirst().offerId());
        assertNotNull(next);
        until(() -> c.endpoint.status().callId() != null, "rings");
        assertTrue(c.answer());
        until(() -> ended(first, "out") != null && ended(first, "in") != null, "old leg over");
        assertEquals("transferred", ended(first, "out").get("reason"));
        assertEquals("transferred", ended(first, "in").get("reason"));
        assertEquals(first, records(next, "out").getFirst().get("prev"));
    }

    @Test
    void aConferenceLegSaysSo() {
        register();
        var first = call(a, "101", b);
        assertTrue(a.endpoint.hold(first));
        var second = call(a, "102", c);
        assertTrue(a.endpoint.conference());
        net.tick(100);
        a.endpoint.hangup();
        net.tick(40);
        for (var id : List.of(first, second)) {
            assertEquals(Boolean.TRUE, ended(id, "out").get("conference"));
        }
    }

    @Test
    void theSimIsNamedAndThePassKept() {
        exchange.open = true;
        exchange.pass = "signed.pass";
        a.endpoint.setSim("sim-1");
        a.endpoint.configure(config("100"));
        until(() -> a.endpoint.status().registered(), "registered");
        assertEquals("sim-1", exchange.registers.getLast().get("sim"));
        assertEquals("signed.pass", a.endpoint.pass());
        a.endpoint.setSim("");
        assertEquals("", a.endpoint.pass());
        until(() -> exchange.registers.getLast().get("sim") == null && a.endpoint.status().registered(), "again");
        assertEquals("", a.endpoint.pass());
    }
}
