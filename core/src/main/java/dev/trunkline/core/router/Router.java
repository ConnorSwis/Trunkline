package dev.trunkline.core.router;

import dev.trunkline.core.addr.Cidr;
import dev.trunkline.core.addr.DeviceId;
import dev.trunkline.core.addr.Ip4;
import dev.trunkline.core.dhcp.LeasePool;
import dev.trunkline.core.service.AccessRules;
import dev.trunkline.core.service.CustomerBook;
import dev.trunkline.core.firewall.Rule;
import java.util.List;
import java.util.Set;

/**
 * Operations on one router (the {@code trunkline_router} peripheral and the GUI). Obtained from
 * {@code NetEngine.router}; every call takes the engine lock. Access control (device password, owner) is the
 * caller's job. Ports are numbered by {@code graph.Face} ordinal.
 */
public interface Router {
    record PortStatus(int port, boolean linked, PortConfig config, long rxPackets, long txPackets, long rxBytes,
            long txBytes, long drops) {
    }

    record Neighbour(DeviceId id, Ip4 address, int port) {
    }

    record PortLease(int port, LeasePool.Lease lease, long secondsLeft) {
    }

    /**
     * A computer (or telephone) on one of the router's networks, or one the router remembers (named, reserved
     * or blocked) which is not there now: then {@code attached} is false and {@code port} is -1.
     */
    record Device(DeviceId id, int port, Ip4 address, int hostId, dev.trunkline.core.graph.NodeKind node,
            boolean wireless, boolean running, boolean attached, long rxPackets, long txPackets, long rxBytes, long txBytes) {
    }

    DeviceId deviceId();

    RouterRole role();

    RouterTier tier();

    /** The provider side of a home router; {@link Wan#NONE} for other routers. */
    Wan wan();

    List<dev.trunkline.core.nat.PortForward> forwards();

    /** Replaces all port forwards, or none. */
    void setForwards(List<dev.trunkline.core.nat.PortForward> forwards);

    /** Translations in use and the most there can be. */
    int natSize();

    int natLimit();

    String name();

    void setName(String name);

    String portName(int port);

    void setPortName(int port, String name);

    /** The record of a device, also one which only counted its use; or null. */
    CustomerBook.Record record(DeviceId device);

    /** The records somebody set something in. */
    List<CustomerBook.Record> records();

    /**
     * Changes a device's record and approval: all of it, or nothing. Throws {@code NetException} with
     * {@code invalid}, {@code limit}, {@code exists}, {@code conflict} or {@code stale_revision}.
     */
    CustomerBook.Result change(DeviceId device, CustomerBook.Change change, CustomerBook.Options options);

    default CustomerBook.Result change(DeviceId device, CustomerBook.Change change) {
        return change(device, change, CustomerBook.Options.NONE);
    }

    /** Removes the record with its use and lifts its block; false if there was none. */
    boolean forget(DeviceId device);

    /** What a request did, or null. */
    CustomerBook.Receipt receipt(String requestId);

    /** The same word programs, events and screens show. */
    CustomerBook.State status(DeviceId device);

    /** Everything refused now: the blocked, and the other home routers of blocked players. */
    Set<DeviceId> barred();

    List<Device> devices();

    Set<DeviceId> trusted();

    /** Whether the port's address is also used by something else, so that the port is switched off. */
    boolean conflicted(int port);

    /** Changes with every change of the configuration; changes made under one engine lock count once. */
    int revision();

    List<PortStatus> ports();

    /** Throws {@code NetException("invalid")} for an unusable configuration. */
    void setPort(int port, PortConfig config);

    /** Connected, static and automatic routes. A static route whose gateway is unreachable has face -1. */
    List<RouteEntry> routes();

    void addRoute(Cidr prefix, Ip4 via, int metric);

    void removeRoute(Cidr prefix);

    List<Rule> firewall();

    void setFirewall(List<Rule> rules);

    List<PortLease> leases();

    List<Neighbour> neighbours();

    void trust(DeviceId other, boolean trusted);

    AccessRules rules();

    void setRules(AccessRules rules);

    /**
     * What this router sells a neighbour: offers it, changes its terms or adds to them, with the rules of a record.
     * An accepted agreement stays accepted and keeps its counters.
     */
    Transit.Sold sell(DeviceId neighbour, Sale sale, CustomerBook.Options options);

    /** Only what was named changes; {@code bytes} -1 and {@code ends} 0 are no limit, {@code rate} 0 none. */
    record Sale(String name, Long rate, Long bytes, Long ends, List<Cidr> routes, long addBytes, long addSeconds) {
    }

    /** The device on one of this router's networks which has the address, or null. */
    DeviceId deviceAt(Ip4 address);
}
