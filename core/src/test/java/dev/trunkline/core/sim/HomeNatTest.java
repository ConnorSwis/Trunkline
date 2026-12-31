package dev.trunkline.core.sim;

import static dev.trunkline.core.sim.Sim.address;
import static dev.trunkline.core.sim.Sim.at;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import dev.trunkline.core.addr.Ip4;
import dev.trunkline.core.engine.Proto;
import dev.trunkline.core.graph.Medium;
import dev.trunkline.core.graph.NodeKind;
import dev.trunkline.core.host.HostStack;
import dev.trunkline.core.nat.PortForward;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** What a home router lets in from the street: answers to its own computers and forwarded ports, nothing else. */
class HomeNatTest {
    /** Longer than a mapping for datagrams is kept. */
    private static final int IDLE = 1300;

    private final Sim sim = new Sim();
    private final HostStack server;
    private final HostStack stranger;
    private final HostStack inside;
    private final int serverSocket;
    private final int insideSocket;

    HomeNatTest() {
        sim.device(NodeKind.ROUTER, 0, 0, 0, Map.of("owner", "isp", "role", "access"));
        sim.device(NodeKind.SWITCH, -1, 0, 0, Map.of("owner", "isp"));
        server = computer(1, "isp", -2, 0);
        stranger = computer(2, "isp", -1, 1);
        sim.cable(Medium.COPPER, 1, 12, 0, 0);
        sim.device(NodeKind.ROUTER, 10, 0, 1, Map.of("owner", "alice", "role", "home", "wan", "auto"));
        sim.cable(Medium.COPPER, 10, 10, 0, 2);
        inside = computer(3, "alice", 10, 3);
        sim.addressed(server, stranger, inside);
        serverSocket = server.datagramOpen(53).id();
        insideSocket = inside.datagramOpen(4000).id();
    }

    private HostStack computer(int id, String owner, int x, int z) {
        sim.device(NodeKind.NIC, x, 0, z, Map.of("owner", owner));
        sim.engine.attachNic(id, "eth0", at(x, 0, z));
        return sim.engine.host(id);
    }

    /** The computer inside asks the server, which so learns the outside address and port of the house. */
    private HostStack.Datagram asked() {
        inside.datagramSend(insideSocket, address(server), 53, new byte[] {1});
        sim.tick(60);
        var question = server.datagramReceive(serverSocket);
        assertNotNull(question, "the question did not reach the server");
        return question;
    }

    @Test
    void anAnswerComesBackAndTheInsideAddressStaysHidden() {
        var question = asked();
        assertNotEquals(address(inside), question.address());
        server.datagramSend(serverSocket, question.address(), question.port(), new byte[] {2});
        sim.tick(60);
        var answer = inside.datagramReceive(insideSocket);
        assertNotNull(answer, "the answer was dropped");
        assertEquals(address(server), answer.address());
        assertArrayEquals(new byte[] {2}, answer.data());
    }

    @Test
    void nobodyElseGetsInThroughTheOpenPort() {
        var question = asked();
        int socket = stranger.datagramOpen(53).id();
        stranger.datagramSend(socket, question.address(), question.port(), new byte[] {3});
        // The same machine from another port is not who was asked either.
        server.datagramSend(server.datagramOpen(54).id(), question.address(), question.port(), new byte[] {3});
        sim.tick(60);
        assertNull(inside.datagramReceive(insideSocket));
    }

    @Test
    void aLateAnswerIsRefusedAndAnEarlyOneKeepsThePortOpen() {
        var question = asked();
        sim.tick(IDLE / 2);
        server.datagramSend(serverSocket, question.address(), question.port(), new byte[] {4});
        sim.tick(IDLE / 2);
        server.datagramSend(serverSocket, question.address(), question.port(), new byte[] {5});
        sim.tick(60);
        assertNotNull(inside.datagramReceive(insideSocket), "the early answer");
        assertNotNull(inside.datagramReceive(insideSocket), "the port stays open while it is used");
        sim.tick(IDLE);
        server.datagramSend(serverSocket, question.address(), question.port(), new byte[] {6});
        sim.tick(60);
        assertNull(inside.datagramReceive(insideSocket), "after a long silence");
    }

    @Test
    void aForwardedPortIsOpenToEverybody() {
        Ip4 house = asked().address();
        sim.engine.router(at(10, 0, 1)).setForwards(
                List.of(new PortForward(Proto.DATAGRAM, 8000, 8000, address(inside), 4000, "game")));
        int socket = stranger.datagramOpen(0).id();
        stranger.datagramSend(socket, house, 8000, new byte[] {7});
        stranger.datagramSend(socket, house, 8001, new byte[] {8});
        sim.tick(60);
        var got = inside.datagramReceive(insideSocket);
        assertNotNull(got, "the forwarded port");
        assertArrayEquals(new byte[] {7}, got.data());
        assertNull(inside.datagramReceive(insideSocket), "the port beside it");
    }
}
