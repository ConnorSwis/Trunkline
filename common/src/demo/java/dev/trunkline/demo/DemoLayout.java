package dev.trunkline.demo;

import java.util.ArrayList;
import java.util.List;

/**
 * Where everything of the demonstration stands, relative to its origin: two LANs along the x axis (north at
 * {@code z=2}, south at {@code z=12}), a router at the west end of each, and a fibre backbone between the two
 * routers. Stations stand on the north side of their cable and face north.
 */
final class DemoLayout {
    static final int MIN_X = -1, MAX_X = 25, MIN_Z = 0, MAX_Z = 23, HEIGHT = 3;
    static final int NORTH_Z = 2, SOUTH_Z = 12;
    /** Where the copper of each network ends. */
    static final int NORTH_END = 17, SOUTH_END = 17;

    /** A computer: its role, the network it is on and its place on the cable. */
    record Station(String name, String role, boolean north, int x, int host, List<String> sign) {
        int z() {
            return (north ? NORTH_Z : SOUTH_Z) - 1;
        }
    }

    /** Stations with a fixed address get {@code .host} of their LAN; the others use DHCP (host 0). */
    static final List<Station> STATIONS = stations();

    private static List<Station> stations() {
        var out = new ArrayList<Station>();
        out.add(new Station("dns-north", "dns", true, 2, 2, List.of("DNS server", "%north%", "edit README.txt")));
        out.add(new Station("web-north", "web", true, 4, 3, List.of("Website", "%north%", "/www/index.html")));
        out.add(new Station("alice", "client", true, 10, 0, List.of("Alice's PC", "browser", "trunkline")));
        out.add(new Station("dns-south", "dns", false, 2, 2, List.of("DNS server", "%south%", "edit README.txt")));
        out.add(new Station("web-south", "app", false, 4, 3, List.of("Dynamic website", "%south%", "/guestbook")));
        out.add(new Station("bob", "client", false, 10, 0, List.of("Bob's PC", "browser", "trunkline")));
        return List.copyOf(out);
    }

    /** The diagnostics station stands on the south router, so it has that router as a peripheral. */
    static final Station DIAG = new Station("diag", "diag", false, 0, 0, List.of("Diagnostics", "diagnose", "edit README.txt"));

    static final int REGISTRY_X = 14, BACKBONE_Z = 7;

    /** For cellphones: an access point and a radio tower on the north cable, and a chest of cellphones. */
    static final int ACCESS_POINT_X = 11, TOWER_X = 13, SUPPLIES_X = 11;
    static final int[] GUIDE_X = { 5, 7 };
    static final int CELLPHONES = 4;
    static final String WIFI = "Trunkline-Demo", CHANNEL = "Trunkline-Tower";

    private DemoLayout() {
    }
}
