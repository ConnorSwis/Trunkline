package dev.trunkline.api;

import static dev.trunkline.api.TrunklineNetwork.call;

import dev.trunkline.core.addr.Cidr;
import dev.trunkline.core.addr.Ip4;
import dev.trunkline.core.engine.NetEngine;
import dev.trunkline.core.graph.NodePos;
import dev.trunkline.core.host.HostListener;
import dev.trunkline.core.host.HostStack;
import dev.trunkline.core.host.InterfaceInfo;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.function.BiConsumer;

/**
 * A host running on a {@link NetworkNodeBlock}, with the socket operations a computer has. No method blocks:
 * connecting and receiving report their progress through {@link #onEvent} and the socket state. All methods are
 * thread safe. Failures are {@link TrunklineException}. When the block is removed the host is gone and every
 * call fails.
 */
public final class ServiceHost {
    private static final String INTERFACE = "eth0";

    private final NetEngine engine;
    private final NodePos pos;
    private final HostStack host;

    ServiceHost(NetEngine engine, NodePos pos, HostStack host) {
        this.engine = engine;
        this.pos = pos;
        this.host = host;
    }

    private HostStack host() {
        if (engine.node(pos) == null) throw new TrunklineException("not_found", "the block was removed");
        return host;
    }

    private Optional<InterfaceInfo> info() {
        return call(() -> host().interfaces().stream().filter(i -> i.name().equals(INTERFACE)).findFirst());
    }

    /** The current address, or empty while there is no link or lease. */
    public Optional<String> address() {
        return info().filter(i -> i.address() != null).map(i -> i.address().address().toString());
    }

    /** Uses a fixed address, such as {@code "10.9.0.5/24"}; {@code gateway} may be null. */
    public void configureStatic(String address, String gateway) {
        call(() -> {
            host().configureStatic(INTERFACE, Cidr.parse(address), gateway == null ? null : Ip4.parse(gateway),
                    List.of());
            return null;
        });
    }

    /** Back to DHCP, which is how a host starts. */
    public void configureDhcp() {
        call(() -> {
            host().configureDhcp(INTERFACE);
            return null;
        });
    }

    /**
     * Receives the events a computer would ({@code trunkline_datagram}, {@code trunkline_readable},
     * {@code trunkline_accept}, {@code trunkline_connected}, {@code trunkline_closed} and so on), with their
     * arguments. The listener may run on any thread, so it must not touch the world.
     */
    public void onEvent(BiConsumer<String, List<Object>> listener) {
        call(() -> {
            HostListener adapter = (name, args) -> listener.accept(name, List.of(args));
            host().setListener(adapter);
            return null;
        });
    }

    /** Port 0 picks a free one. Returns the socket. */
    public int openDatagram(int port) {
        return call(() -> host().datagramOpen(port).id());
    }

    public void sendDatagram(int socket, String address, int port, byte[] data) {
        call(() -> {
            host().datagramSend(socket, Ip4.parse(address), port, data);
            return null;
        });
    }

    public Optional<Datagram> receiveDatagram(int socket) {
        return call(() -> Optional.ofNullable(host().datagramReceive(socket))
                .map(d -> new Datagram(d.address().toString(), d.port(), d.data())));
    }

    /** Starts connecting a stream; wait for {@link SocketState#ESTABLISHED}. */
    public int connect(String address, int port) {
        return call(() -> host().connect(Ip4.parse(address), port));
    }

    public int listen(int port) {
        return call(() -> host().listen(port, engine.limits().defaultBacklog));
    }

    public Optional<Connection> accept(int listener) {
        return call(() -> Optional.ofNullable(host().accept(listener))
                .map(a -> new Connection(a.id(), a.address().toString(), a.port())));
    }

    /** Returns how many bytes were taken; 0 means try again later. */
    public int send(int socket, byte[] data) {
        return call(() -> host().send(socket, data));
    }

    /** Empty if nothing has arrived; fails with {@code closed} or {@code reset} at the end of the stream. */
    public Optional<byte[]> receive(int socket, int max) {
        return call(() -> Optional.ofNullable(host().receive(socket, max)));
    }

    public SocketState state(int socket) {
        return call(() -> SocketState.valueOf(host().socket(socket).state().toUpperCase(Locale.ROOT)));
    }

    public void close(int socket) {
        call(() -> {
            host().close(socket);
            return null;
        });
    }

    /** Walks the path to an address without sending anything; {@code port} 0 skips the program check. */
    public List<Diagnosis> diagnose(String address, int port) {
        return call(() -> engine.diagnose(host().id, Ip4.parse(address), port).stream()
                .map(c -> new Diagnosis(c.name(), c.ok(), c.detail())).toList());
    }
}
