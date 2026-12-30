package dev.trunkline.core.sim;

import static dev.trunkline.core.sim.Sim.address;
import static dev.trunkline.core.sim.Sim.at;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.trunkline.core.addr.Cidr;
import dev.trunkline.core.host.HostStack;
import dev.trunkline.core.service.AccessRules;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * A telephone without a plan on a closed network: the customer is on router A, the exchange (a free address) and
 * the caller are behind router B.
 */
class IntroductionTest {
    private final Sim sim = new Sim();
    private final HostStack phone;
    private final HostStack exchange;
    private final HostStack caller;
    private final HostStack stranger;
    private final int phoneSocket;
    private final int exchangeSocket;
    private final int callerSocket;
    private final int strangerSocket;

    IntroductionTest() {
        var hosts = sim.twoRouters();
        phone = hosts[0];
        exchange = hosts[1];
        caller = sim.computer(8, 11, 0, 1);
        stranger = sim.computer(9, 11, 0, -1);
        sim.addressed(caller, stranger);
        sim.engine.router(at(0, 0, 0)).setRules(new AccessRules(false, "https://isp.craft/buy",
                List.of(Cidr.parse(address(exchange) + "/32"))));
        sim.tick(30);
        phoneSocket = phone.datagramOpen(5060).id();
        exchangeSocket = exchange.datagramOpen(5060).id();
        callerSocket = caller.datagramOpen(5060).id();
        strangerSocket = stranger.datagramOpen(5060).id();
    }

    private void send(HostStack from, int socket, HostStack to, String text) {
        from.datagramSend(socket, address(to), 5060, text.getBytes(StandardCharsets.UTF_8));
        sim.tick(40);
    }

    private String introduce() {
        return "{\"v\":1,\"m\":\"INTRODUCE\",\"call\":\"abcdef00-0001\",\"seq\":1,\"caller\":\"ip:"
                + address(caller) + ":5060\"}";
    }

    private void drain(HostStack host, int socket) {
        while (host.datagramReceive(socket) != null) {
            // what is already waiting is not what the step is about
        }
    }

    @Test
    void theExchangesCallerGetsThroughAndNobodyElse() {
        send(caller, callerSocket, phone, "too early");
        assertNull(phone.datagramReceive(phoneSocket), "closed before anything was announced");

        send(phone, phoneSocket, exchange, "REGISTER");
        send(exchange, exchangeSocket, phone, introduce());
        drain(phone, phoneSocket);

        send(caller, callerSocket, phone, "INVITE");
        assertNotNull(phone.datagramReceive(phoneSocket));
        send(phone, phoneSocket, caller, "RINGING");
        assertNotNull(caller.datagramReceive(callerSocket));

        send(stranger, strangerSocket, phone, "INVITE");
        assertNull(phone.datagramReceive(phoneSocket), "only the caller who was named");
        send(phone, phoneSocket, stranger, "hello");
        assertNull(stranger.datagramReceive(strangerSocket));

        sim.tick(2500);
        send(caller, callerSocket, phone, "much later");
        assertNull(phone.datagramReceive(phoneSocket), "the way closes when the call is over");
    }

    /** A card without a plan, and a helper outside which the exchange was made to name. */
    private void opened() {
        send(phone, phoneSocket, exchange, "REGISTER");
        send(exchange, exchangeSocket, phone, introduce());
        drain(phone, phoneSocket);
    }

    @Test
    void anIntroducedWayCarriesNoBulkTransfer() {
        opened();
        var block = "x".repeat(4000);
        int arrived = 0;
        for (int i = 0; i < 40; i++) {
            caller.datagramSend(callerSocket, address(phone), 5060, block.getBytes(StandardCharsets.UTF_8));
            sim.tick(5);
            while (phone.datagramReceive(phoneSocket) != null) arrived++;
        }
        sim.tick(40);
        while (phone.datagramReceive(phoneSocket) != null) arrived++;
        // 16 KiB at once and 512 bytes a second over ten seconds.
        assertTrue(arrived >= 1 && arrived <= 6, "arrived: " + arrived);
        for (int i = 0; i < 40; i++) {
            phone.datagramSend(phoneSocket, address(caller), 5060, block.getBytes(StandardCharsets.UTF_8));
            sim.tick(5);
        }
        sim.tick(40);
        int out = 0;
        while (caller.datagramReceive(callerSocket) != null) out++;
        assertTrue(out <= 3, "the budget is one for both directions: " + out);
    }

    @Test
    void anIntroducedWayEndsHoweverBusyItIsKept() {
        opened();
        for (int ticks = 0; ticks < 144000; ticks += 2000) {
            sim.tick(2000);
            send(phone, phoneSocket, caller, "KEEPALIVE");
        }
        drain(caller, callerSocket);
        send(phone, phoneSocket, caller, "still here");
        assertNull(caller.datagramReceive(callerSocket));
    }

    @Test
    void anExchangeTheCardNeverWroteToOpensNothing() {
        send(exchange, exchangeSocket, phone, introduce());
        drain(phone, phoneSocket);
        send(caller, callerSocket, phone, "INVITE");
        assertNull(phone.datagramReceive(phoneSocket));
    }
}
