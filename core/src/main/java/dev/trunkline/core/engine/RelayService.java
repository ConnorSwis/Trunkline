package dev.trunkline.core.engine;

import dev.trunkline.core.addr.Ip4;
import dev.trunkline.core.host.HostStack;
import dev.trunkline.core.json.Json;
import dev.trunkline.core.locker.LockerGuard;
import dev.trunkline.core.relay.RelayKey;
import dev.trunkline.core.relay.Relays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

/** Serves the relays' port on their built-in hosts. All state is guarded by the engine lock. */
final class RelayService implements Relays {
    private static final int MAX_DATAGRAM = 1500;

    private final class Device {
        final HostStack host;
        final Handler handler;
        final LockerGuard guard = new LockerGuard(RelayKey::proves);
        final int port;

        Device(HostStack host, Handler handler) {
            this.host = host;
            this.handler = handler;
            port = host.openService(PORT, this::receive);
        }

        private void receive(Ip4 from, int fromPort, byte[] data) {
            Object parsed;
            try {
                parsed = Json.parse(data, MAX_DATAGRAM);
            } catch (Json.JsonException e) {
                return;
            }
            if (!(parsed instanceof Map<?, ?> message) || !"relay".equals(message.get("trunkline"))
                    || !(message.get("id") instanceof Long id)) {
                return;
            }
            var source = from.toString();
            long now = engine.env().now();
            if ("hello".equals(message.get("t"))) {
                var nonce = guard.hello(source, now);
                if (nonce != null) send(from, fromPort, "nonce", id, Map.of("nonce", nonce));
                return;
            }
            if (!"call".equals(message.get("t")) || !(message.get("nonce") instanceof String nonce)
                    || !(message.get("body") instanceof String body) || !(message.get("proof") instanceof String proof)) {
                return;
            }
            var key = handler.key();
            var result = guard.call(source, key, nonce, body, proof, now);
            switch (result.verdict()) {
                case REFUSE -> send(from, fromPort, "refused", id, Map.of());
                case AGAIN -> reply(from, fromPort, id, key, nonce, result.reply());
                case RUN -> engine.later(() -> handler.call(body, text -> engine.locked(() -> {
                    guard.answered(nonce, text);
                    if (devices.get(host.id) == this) reply(from, fromPort, id, key, nonce, text);
                    return null;
                })));
                case SILENT -> {
                }
            }
        }

        private void reply(Ip4 to, int toPort, long id, String key, String nonce, String body) {
            send(to, toPort, "reply", id, Map.of("body", body, "proof", RelayKey.proof(key, "reply", nonce, body)));
        }

        private void send(Ip4 to, int toPort, String type, long id, Map<String, Object> more) {
            var message = new LinkedHashMap<String, Object>();
            message.put("trunkline", "relay");
            message.put("t", type);
            message.put("id", id);
            message.putAll(more);
            host.sendService(port, to, toPort, Json.writeBytes(message));
        }
    }

    private final NetEngine engine;
    private final Map<Integer, Device> devices = new HashMap<>();

    RelayService(NetEngine engine) {
        this.engine = engine;
    }

    @Override
    public void attach(int hostId, Handler handler) {
        engine.locked(() -> {
            if (!devices.containsKey(hostId)) devices.put(hostId, new Device(engine.host(hostId), handler));
            return null;
        });
    }

    @Override
    public void remove(int hostId) {
        engine.locked(() -> {
            var device = devices.remove(hostId);
            if (device != null) device.host.closeService(device.port);
            return null;
        });
    }
}
