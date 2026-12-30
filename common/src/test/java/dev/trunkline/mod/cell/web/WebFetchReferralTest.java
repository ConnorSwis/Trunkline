package dev.trunkline.mod.cell.web;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.trunkline.core.addr.Ip4;
import dev.trunkline.core.engine.NetEngine;
import dev.trunkline.core.engine.NetLimits;
import dev.trunkline.core.graph.Medium;
import dev.trunkline.core.graph.NodeKind;
import dev.trunkline.core.graph.NodePos;
import dev.trunkline.core.graph.NodeSpec;
import dev.trunkline.core.host.HostStack;
import dev.trunkline.core.json.Json;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.Test;

/** A name server which only refers, as the registry does for a delegated domain: the phone asks on. */
class WebFetchReferralTest {
    private static NodePos at(int x, int z) {
        return new NodePos("overworld", x, 0, z);
    }

    private static Ip4 address(HostStack host) {
        var info = host.interfaces().getFirst();
        return info.address() == null ? null : info.address().address();
    }

    @Test
    void thePhoneFollowsAReferralToTheOwnersNameServer() {
        var engine = new NetEngine(new NetLimits(), 1234, (host, name, args) -> { });
        engine.setNanoClock(() -> 0);
        engine.put(NodeSpec.device(at(0, 0), NodeKind.ROUTER));
        var hosts = new HostStack[3];
        for (int i = 0; i < 3; i++) {
            engine.put(NodeSpec.cable(at(i + 1, 0), Medium.COPPER));
            engine.put(NodeSpec.device(at(i + 1, 1), NodeKind.NIC));
            engine.attachNic(i + 1, "eth0", at(i + 1, 1));
            hosts[i] = engine.host(i + 1);
        }
        var phone = hosts[0];
        var refers = hosts[1];
        var owner = hosts[2];
        long tick = 0;
        while (address(phone) == null || address(refers) == null || address(owner) == null) {
            engine.tick(++tick);
            if (tick > 400) throw new AssertionError("no addresses");
        }
        var mine = phone.interfaces().getFirst();
        phone.configureStatic("eth0", mine.address(), mine.gateway(), List.of(address(refers)));

        int first = refers.datagramOpen(53).id();
        int second = owner.datagramOpen(53).id();
        int listener = owner.listen(80, 4);
        var fetch = new WebFetch(phone, WebUrl.parse("http://site.craft/"), "GET", null, null, 4096, new Random(1),
                null);
        int page = -1;
        for (int i = 0; i < 200 && !fetch.done(); i++) {
            engine.tick(++tick);
            fetch.tick(tick);
            reply(refers, first, Map.of("an", List.of(),
                    "ns", List.of(Map.of("n", "site.craft", "t", "NS", "ttl", 60L, "d", "ns.site.craft")),
                    "ar", List.of(Map.of("n", "ns.site.craft", "t", "A", "ttl", 60L, "a", address(owner).toString()))));
            reply(owner, second, Map.of("ns", List.of(), "ar", List.of(),
                    "an", List.of(Map.of("n", "site.craft", "t", "A", "ttl", 60L, "a", address(owner).toString()))));
            if (page < 0) {
                var accepted = owner.accept(listener);
                if (accepted != null) page = accepted.id();
            } else if (owner.receive(page, 4096) != null) {
                owner.send(page, "HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\nhi".getBytes(StandardCharsets.UTF_8));
            }
        }
        assertEquals(null, fetch.error());
        assertEquals(200, fetch.response().status());
    }

    private static void reply(HostStack server, int socket, Map<String, Object> records) {
        var query = server.datagramReceive(socket);
        if (query == null) return;
        var asked = (Map<?, ?>) Json.parse(query.data(), 8192);
        var reply = new java.util.LinkedHashMap<String, Object>(records);
        reply.put("v", 1L);
        reply.put("id", asked.get("id"));
        reply.put("q", asked.get("q"));
        reply.put("t", asked.get("t"));
        reply.put("rc", "ok");
        server.datagramSend(socket, query.address(), query.port(), Json.writeBytes(reply));
    }
}
