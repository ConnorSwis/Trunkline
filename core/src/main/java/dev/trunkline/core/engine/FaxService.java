package dev.trunkline.core.engine;

import dev.trunkline.core.addr.Ip4;
import dev.trunkline.core.fax.FaxDocument;
import dev.trunkline.core.fax.FaxInbox;
import dev.trunkline.core.fax.FaxLine;
import dev.trunkline.core.fax.FaxResult;
import dev.trunkline.core.fax.Faxes;
import dev.trunkline.core.host.HostStack;
import dev.trunkline.core.host.InterfaceInfo;
import dev.trunkline.core.phone.FaxEndpoint;
import dev.trunkline.core.phone.FaxTransport;
import dev.trunkline.core.phone.PhoneConfig;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Runs a {@link FaxEndpoint} on each attached telephone's host. Whatever arrives from outside (datagrams,
 * signature checks) waits for the next tick, so that inboxes are only ever called on the server thread.
 */
final class FaxService implements Faxes {
    private static final int MAX_ARRIVALS = 256;

    private static final ExecutorService WORKERS = Executors.newSingleThreadExecutor(task -> {
        var thread = new Thread(task, "trunkline-fax-check");
        thread.setDaemon(true);
        return thread;
    });

    private final class Device implements FaxTransport {
        final HostStack host;
        final int id;
        final FaxEndpoint endpoint;
        final int dnsPort;
        int listener;
        final ConcurrentLinkedQueue<Runnable> arrivals = new ConcurrentLinkedQueue<>();
        final AtomicInteger waiting = new AtomicInteger();

        Device(int hostId, HostStack host) {
            this.id = hostId;
            this.host = host;
            dnsPort = host.openService(0, (from, port, data) -> arrived(() -> endpointReceiveDns(from, port, data)));
            endpoint = new FaxEndpoint(this);
        }

        private void endpointReceiveDns(Ip4 from, int port, byte[] data) {
            endpoint.receiveDns(from, port, data);
        }

        /** Bounded: what a flood brings beyond this is dropped, as on any network. */
        void arrived(Runnable work) {
            if (waiting.incrementAndGet() > MAX_ARRIVALS) waiting.decrementAndGet();
            else arrivals.add(work);
        }

        void tick() {
            Runnable work;
            while ((work = arrivals.poll()) != null) {
                waiting.decrementAndGet();
                work.run();
            }
            endpoint.tick();
        }

        @Override
        public long now() {
            return engine.env().now();
        }

        @Override
        public Random random() {
            return engine.env().random();
        }

        @Override
        public String send(Ip4 to, int port, byte[] data) {
            return line.send(id, to, port, data);
        }

        @Override
        public void sendDns(Ip4 server, byte[] data) {
            host.sendService(dnsPort, server, 53, data);
        }

        private InterfaceInfo configured() {
            for (var info : engine.env().interfaces(host)) {
                if (info.up() && info.address() != null) return info;
            }
            return null;
        }

        @Override
        public Ip4 localAddress() {
            var info = configured();
            return info == null ? null : info.address().address();
        }

        @Override
        public List<Ip4> dnsServers() {
            var info = configured();
            return info == null ? List.of() : info.dns();
        }

        @Override
        public void offLock(Supplier<Boolean> work, Consumer<Boolean> done) {
            WORKERS.execute(() -> {
                boolean result;
                try {
                    result = work.get();
                } catch (RuntimeException e) {
                    result = false;
                }
                boolean verdict = result;
                arrivals.add(() -> done.accept(verdict));
                waiting.incrementAndGet();
            });
        }

        @Override
        public int receivePerMinute() {
            return receivePerMinute;
        }

        @Override
        public PhoneConfig config() {
            return line.config(id);
        }

        @Override
        public boolean registered() {
            return line.registered(id);
        }

        @Override
        public int expose(Ip4 peer, int port, long ticks) {
            return engine.env().expose(host, Proto.STREAM, port, peer, ticks);
        }

        @Override
        public void unexpose(Ip4 peer, int port) {
            engine.env().unexpose(host, Proto.STREAM, port, peer);
        }

        @Override
        public boolean listen() {
            try {
                listener = host.listen(PORT, 4);
                return true;
            } catch (NetException e) {
                return false;
            }
        }

        @Override
        public Stream accept() {
            try {
                var accepted = host.accept(listener);
                return accepted == null ? null : stream(accepted.id(), accepted.address());
            } catch (NetException e) {
                return null;
            }
        }

        @Override
        public Stream connect(Ip4 address, int port) {
            return stream(host.connect(address, port), address);
        }

        private Stream stream(int sid, Ip4 peer) {
            return new Stream() {
                private boolean closed;

                @Override
                public Ip4 peer() {
                    return peer;
                }

                @Override
                public int send(byte[] data, int offset) {
                    var rest = java.util.Arrays.copyOfRange(data, offset, Math.min(data.length, offset + 4096));
                    return host.send(sid, rest);
                }

                @Override
                public byte[] receive() {
                    return host.receive(sid, 4096);
                }

                @Override
                public void close() {
                    if (closed) return;
                    closed = true;
                    try {
                        host.close(sid);
                    } catch (NetException ignored) {
                        // The host has gone, and its sockets with it.
                    }
                }
            };
        }
    }

    private final NetEngine engine;
    private final FaxLine line;
    private final Map<Integer, Device> devices = new LinkedHashMap<>();

    private int receivePerMinute = 6;

    @Override
    public void receivePerMinute(int perMinute) {
        engine.locked(() -> receivePerMinute = Math.max(1, perMinute));
    }

    FaxService(NetEngine engine, FaxLine line) {
        this.engine = engine;
        this.line = line;
    }

    @Override
    public boolean attach(int hostId, FaxInbox inbox) {
        return engine.locked(() -> {
            var device = devices.get(hostId);
            if (device == null) {
                var host = engine.existingHost(hostId);
                if (host == null) throw new NetException("not_found", "no such phone");
                device = new Device(hostId, host);
                devices.put(hostId, device);
                var added = device;
                line.listen(hostId, (from, port, data) -> {
                    var copy = data.clone();
                    added.arrived(() -> added.endpoint.receive(from, port, copy));
                });
            }
            return device.endpoint.receiveInto(inbox);
        });
    }

    @Override
    public void detach(int hostId) {
        engine.locked(() -> {
            remove(hostId);
            return null;
        });
    }

    @Override
    public void send(int hostId, String id, String target, FaxDocument document, long sentAt,
            Consumer<FaxResult> done) {
        engine.locked(() -> {
            var device = devices.get(hostId);
            if (device == null) throw new NetException("not_found", "no such phone");
            device.endpoint.send(id, line.nearby(hostId, target), document, sentAt, done);
            return null;
        });
    }

    @Override
    public boolean sending(int hostId, String id) {
        return engine.locked(() -> {
            var device = devices.get(hostId);
            return device != null && device.endpoint.sending(id);
        });
    }

    /** Lock held: the telephone is going away. */
    void remove(int hostId) {
        var device = devices.remove(hostId);
        if (device == null) return;
        device.endpoint.shutdown();
        line.listen(hostId, null);
        device.host.closeService(device.dnsPort);
        if (device.listener != 0) {
            try {
                device.host.close(device.listener);
            } catch (NetException ignored) {
                // Already closed with the host.
            }
        }
    }

    /** Lock held. */
    void tick() {
        for (var device : new ArrayList<>(devices.values())) {
            if (device.host.running() && devices.get(device.id) == device) device.tick();
        }
    }
}
