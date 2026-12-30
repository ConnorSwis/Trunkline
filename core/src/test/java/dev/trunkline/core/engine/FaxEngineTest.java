package dev.trunkline.core.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.trunkline.core.addr.Ip4;
import dev.trunkline.core.fax.FaxDocument;
import dev.trunkline.core.fax.FaxInbox;
import dev.trunkline.core.fax.FaxLine;
import dev.trunkline.core.fax.FaxResult;
import dev.trunkline.core.fax.ReceivedFax;
import dev.trunkline.core.graph.NodeKind;
import dev.trunkline.core.graph.NodePos;
import dev.trunkline.core.graph.NodeSpec;
import dev.trunkline.core.phone.PhoneConfig;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** The page stream over the real network: two phone nodes behind one router, a full-sized fax. */
class FaxEngineTest {
    @Test
    void sixteenFullPagesCrossTheRealNetwork() {
        var engine = new NetEngine(new NetLimits(), 7, (host, name, args) -> {
        });
        var router = new NodePos("overworld", 0, 0, 0);
        var left = new NodePos("overworld", -1, 0, 0);
        var right = new NodePos("overworld", 1, 0, 0);
        engine.put(NodeSpec.device(router, NodeKind.ROUTER));
        engine.put(NodeSpec.device(left, NodeKind.PHONE));
        engine.put(NodeSpec.device(right, NodeKind.PHONE));
        int a = engine.phones().hostId(left);
        int b = engine.phones().hostId(right);
        long[] tick = { 0 };
        Map<Integer, FaxLine.Signals> signals = new HashMap<>();
        // A stand-in for the telephone's port until the two are one.
        var line = new FaxLine() {
            @Override
            public void listen(int host, Signals next) {
                if (next == null) return;
                signals.put(host, next);
                engine.existingHost(host).openService(5070, (from, port, data) -> signals.get(host).receive(from, port, data));
            }

            @Override
            public String send(int host, Ip4 to, int port, byte[] data) {
                engine.locked(() -> engine.existingHost(host).sendService(5070, to, port, data));
                return null;
            }

            @Override
            public PhoneConfig config(int host) {
                return null;
            }

            @Override
            public boolean registered(int host) {
                return false;
            }
        };
        var faxes = new FaxService(engine, line);
        List<ReceivedFax> stored = new ArrayList<>();
        var inbox = new FaxInbox() {
            @Override
            public String admit(String from, boolean verified) {
                return null;
            }

            @Override
            public String stored(String from, String id) {
                return null;
            }

            @Override
            public boolean store(ReceivedFax fax) {
                return stored.add(fax);
            }
        };
        assertTrue(faxes.attach(a, inbox));
        assertTrue(faxes.attach(b, inbox));
        var there = engine.existingHost(b);
        for (int i = 0; i < 400 && (there.interfaces().getFirst().address() == null
                || engine.existingHost(a).interfaces().getFirst().address() == null); i++) {
            engine.tick(++tick[0]);
        }
        var page = "full page. ".repeat(744);
        var document = new FaxDocument("Big", java.util.Collections.nCopies(16, page));
        assertTrue(document.valid());
        List<FaxResult> results = new ArrayList<>();
        faxes.send(a, UUID.randomUUID().toString(), "ip:" + there.interfaces().getFirst().address().address() + ":5070",
                document, 1, results::add);
        for (int i = 0; i < 1200 && results.isEmpty(); i++) {
            engine.tick(++tick[0]);
            faxes.tick();
        }
        assertEquals(1, results.size());
        assertTrue(results.getFirst().ok(), results.toString());
        assertEquals(document, stored.getFirst().document());
    }

    @Test
    void aBareNumberWithoutAnExchangeReachesAFaxNearby() {
        var engine = new NetEngine(new NetLimits(), 7, (host, name, args) -> {
        });
        var router = new NodePos("overworld", 0, 0, 0);
        var left = new NodePos("overworld", -1, 0, 0);
        var right = new NodePos("overworld", 1, 0, 0);
        engine.put(NodeSpec.device(router, NodeKind.ROUTER));
        engine.put(NodeSpec.device(left, NodeKind.PHONE));
        engine.put(NodeSpec.device(right, NodeKind.PHONE));
        int a = engine.phones().hostId(left);
        int b = engine.phones().hostId(right);
        engine.phones().configure(a, new PhoneConfig("101", null, null, null, null));
        engine.phones().configure(b, new PhoneConfig("202", null, null, null, null));
        List<ReceivedFax> stored = new ArrayList<>();
        var inbox = new FaxInbox() {
            @Override
            public String admit(String from, boolean verified) {
                return null;
            }

            @Override
            public String stored(String from, String id) {
                return null;
            }

            @Override
            public boolean store(ReceivedFax fax) {
                return stored.add(fax);
            }
        };
        assertTrue(engine.faxes().attach(a, inbox));
        assertTrue(engine.faxes().attach(b, inbox));
        long tick = 0;
        for (int i = 0; i < 400; i++) engine.tick(++tick);
        List<FaxResult> results = new ArrayList<>();
        var document = new FaxDocument("Note", List.of("hello"));
        engine.faxes().send(a, UUID.randomUUID().toString(), "202", document, 1, results::add);
        for (int i = 0; i < 1200 && results.isEmpty(); i++) engine.tick(++tick);
        assertEquals(1, results.size());
        assertTrue(results.getFirst().ok(), results.toString());
        assertEquals(document, stored.getFirst().document());
    }
}
