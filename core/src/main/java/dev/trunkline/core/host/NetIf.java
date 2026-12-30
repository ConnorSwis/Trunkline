package dev.trunkline.core.host;

import dev.trunkline.core.addr.Cidr;
import dev.trunkline.core.addr.DeviceId;
import dev.trunkline.core.addr.Ip4;
import dev.trunkline.core.graph.NodePos;
import dev.trunkline.core.graph.PortRef;
import java.util.List;

/** Engine-internal state of one interface. Guarded by the engine lock; programs see {@link InterfaceInfo}. */
public final class NetIf {
    public enum Dhcp {
        IDLE, SELECTING, REQUESTING, BOUND, RENEWING, RELEASED
    }

    public final int hostId;
    public final String name;
    public final boolean wireless;
    public final DeviceId device;
    /** The NIC node; for a wireless interface, its current position. */
    public NodePos pos;
    /** The access point or tower a wireless interface is associated with. */
    public PortRef associated;
    /** For a wireless interface, the player its computer belongs to, or "" when nobody knows. Not saved. */
    public String owner = "";
    public String ssid = "";
    public String key = "";
    /** Narrows a wireless interface to one kind ("ap", "tower", "none") or owner; null is any. Not saved. */
    public String onlyKind;
    public String onlyOwner;

    public boolean staticMode;
    /** True for the registry's fixed anycast address. */
    public boolean anycast;
    public Cidr staticAddress;
    public Ip4 staticGateway;
    public List<Ip4> staticDns = List.of();

    public Cidr address;
    public Ip4 gateway;
    public List<Ip4> dns = List.of();
    public long leaseExpires;
    /** When a program last made this interface ask for, or give back, a lease. */
    public long askedAt = -1_000;
    public long releasedAt = -1_000;
    public long leaseTicks;
    /** From DHCP: the page of a network which wants a sign-up, or null. */
    public String portal;

    public Dhcp dhcp = Dhcp.IDLE;
    public int xid;
    public Ip4 dhcpServer;
    public Ip4 dhcpOffer;
    public long dhcpRetryAt;
    public int dhcpAttempts;

    /** Order in which the address was taken: the earliest claimant keeps a duplicated address. */
    public long claim;
    public boolean conflict;
    public boolean linked;
    public boolean up;
    public String reason = "no_link";

    public long rxPackets, txPackets, rxBytes, txBytes, drops;

    public NetIf(int hostId, String name, boolean wireless, DeviceId device, NodePos pos) {
        this.hostId = hostId;
        this.name = name;
        this.wireless = wireless;
        this.device = device;
        this.pos = pos;
    }

    /** The attachment point in the topology, or null for an unassociated wireless interface. */
    public PortRef port() {
        return wireless ? associated : PortRef.device(pos);
    }

    /** The address packets can be sent from and to, or null. */
    public Ip4 usableAddress() {
        return up && address != null && !conflict ? address.address() : null;
    }
}
