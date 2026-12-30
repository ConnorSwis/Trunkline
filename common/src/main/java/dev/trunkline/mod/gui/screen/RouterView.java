package dev.trunkline.mod.gui.screen;

import java.util.List;
import net.minecraft.core.BlockPos;

public record RouterView(BlockPos pos, boolean manage, int revision, Health health, String name, String owner,
        List<Port> ports, List<DeviceRow> devices, List<RuleRow> rules, List<Route> routes,
        List<Neighbour> neighbours, boolean passwordSet, String deviceId, int otherNetworks, boolean namesReachable, Access access,
        List<Customer> customers, Business business, String tier, Internet internet, List<ComputerRow> computers,
        List<LinkRow> links, boolean approval, List<WaitingDevice> waiting, int approved) implements ScreenView {
    /** A view with nothing about device approval. */
    public RouterView(BlockPos pos, boolean manage, int revision, Health health, String name, String owner,
            List<Port> ports, List<DeviceRow> devices, List<RuleRow> rules, List<Route> routes,
            List<Neighbour> neighbours, boolean passwordSet, String deviceId, int otherNetworks,
            boolean namesReachable, Access access, List<Customer> customers, Business business, String tier,
            Internet internet, List<ComputerRow> computers, List<LinkRow> links) {
        this(pos, manage, revision, health, name, owner, ports, devices, rules, routes, neighbours, passwordSet,
                deviceId, otherNetworks, namesReachable, access, customers, business, tier, internet, computers, links,
                false, List.of(), 0);
    }

    /** A view with nothing about roles, rights or links. */
    public RouterView(BlockPos pos, boolean manage, int revision, Health health, String name, String owner,
            List<Port> ports, List<DeviceRow> devices, List<RuleRow> rules, List<Route> routes,
            List<Neighbour> neighbours, boolean passwordSet, String deviceId, int otherNetworks,
            boolean namesReachable, Access access, List<Customer> customers, Business business) {
        this(pos, manage, revision, health, name, owner, ports, devices, rules, routes, neighbours, passwordSet,
                deviceId, otherNetworks, namesReachable, access, customers, business, "", Internet.HIDDEN, List.of(),
                List.of());
    }

    /**
     * The role and what belongs to it. {@code wanSide} and {@code wanSet} are a side or -1 (none, or automatic);
     * {@code state} is none, restricted, active or fault; {@code provider} is the number set, or empty.
     */
    public record Internet(String role, String state, int wanSide, String address, int wanSet, int mappings,
            int limit, int forwardLimit, List<Forward> forwards, String provider, String providerName,
            List<Customer> uplink) {
        public static final Internet HIDDEN = new Internet("routed", "none", -1, "", -1, 0, 0, 0, List.of(), "", "",
                List.of());
    }

    public record Forward(String proto, int first, int last, String to, int toPort, String name) {
    }

    /** A computer with rights on the router, or asking for them ({@code asking}). */
    public record ComputerRow(int id, String label, boolean lines, boolean routes, boolean settings,
            boolean asking) {
    }

    /** One connection. Rates in bytes a second, {@code queueUs} the longest wait, {@code drops} lately. */
    public record LinkRow(int port, String neighbour, boolean up, long limit, long use, long queueUs, long drops) {
    }

    /** Suggestions to customers, and the transit this router sells and buys. */
    public record Business(String home, String search, String directory, boolean agreementsOnly, List<Deal> deals) {
        public static final Business HIDDEN = new Business("", "", "", false, List.of());
    }

    /** An agreement with another router; {@code selling} if this one carries it. {@code moved} is both directions. */
    public record Deal(String router, boolean selling, long rate, long allowance, boolean accepted, String state,
            long moved) {
    }

    /** What applies to devices without service. */
    public record Access(boolean open, String portal, List<String> free) {
        public static final Access HIDDEN = new Access(true, "", List.of());
    }

    /**
     * A house, a phone or a device with its record. {@code name} is what is shown, {@code given} what the router's
     * owner called it, {@code state} the word programs see. {@code down} and {@code up} 0 and {@code bytes} -1 mean no
     * limit; {@code minutes} -1 never ends; {@code used} is what it has moved. On a home router the same stands for its
     * own provider.
     */
    public record Customer(String id, String name, String given, String address, String state, long down, long up,
            long bytes, long minutes, boolean service, boolean blocked, long used, boolean online) {
    }

    /** One of the six sides. Empty strings mean unset. */
    public record Port(int side, String name, boolean linked, boolean enabled, boolean auto, String address,
            boolean dhcp, String first, String last, String defaultFirst, String defaultLast, List<String> dns,
            Attached attached, int devices, long rxBytes, long txBytes, long rxPackets, long txPackets, long drops) {
    }

    /** A firewall rule; empty strings and port 0 mean any. */
    /**
     * {@code action} is "allow" or "block". It is spelled out so that a form in which nothing was chosen cannot
     * become a rule by itself.
     */
    public record RuleRow(String action, String proto, String from, String to, int portLow, int portHigh) {
    }

    public enum RouteSource {
        CONNECTED, STATIC, AUTO
    }

    public record Route(String prefix, String via, int side, int metric, RouteSource source) {
    }

    /** A router on one of the networks, or one which is trusted but not there now ({@code side} -1). */
    public record Neighbour(String id, String address, String name, int side, boolean trusted) {
    }
}
