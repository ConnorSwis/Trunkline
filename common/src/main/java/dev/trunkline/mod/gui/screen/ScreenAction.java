package dev.trunkline.mod.gui.screen;

import dev.trunkline.mod.gui.screen.RouterView.RuleRow;
import java.util.List;

/** Everything a device screen can ask the server to do. Nothing in one is trusted. */
public sealed interface ScreenAction {
    record Close() implements ScreenAction {
    }

    /** The actions of the wireless, backbone and interface screens. */
    record Wireless(WirelessAction action) implements ScreenAction {
    }

    record SetName(String name) implements ScreenAction {
    }

    /** {@code first} and {@code last} empty mean the usual range; an empty DNS list means the name registry. */
    record SavePort(int side, String name, boolean enabled, boolean auto, String address, boolean dhcp, String first,
            String last, List<String> dns) implements ScreenAction {
    }

    record ResetPort(int side) implements ScreenAction {
    }

    record EnableAll() implements ScreenAction {
    }

    /** Replaces the rule at {@code index}. */
    record EditRule(int index, RuleRow rule) implements ScreenAction {
    }

    /** Inserts before {@code index}; -1 or past the end appends. */
    record AddRule(int index, RuleRow rule) implements ScreenAction {
    }

    record DeleteRule(int index) implements ScreenAction {
    }

    record MoveRule(int from, int to) implements ScreenAction {
    }

    /** Only web pages (and the name lookups they need) for {@code from}, or for everybody if it is empty. */
    record WebOnly(String from) implements ScreenAction {
    }

    /** Adds a route, or replaces the one for {@code old} if that is not empty. */
    record SaveRoute(String old, String prefix, String via, int metric) implements ScreenAction {
    }

    record DeleteRoute(String prefix) implements ScreenAction {
    }

    /** An empty {@code reserved} means no reserved address. */
    record SaveDevice(String id, String name, String reserved) implements ScreenAction {
    }

    record BlockDevice(String id, boolean blocked) implements ScreenAction {
    }

    /** Drops the name, reservation and block of a device. */
    record ForgetDevice(String id) implements ScreenAction {
    }

    /**
     * The name and the service of a customer. {@code bytes} -1 and {@code rate} 0 are no limit and {@code minutes} 0
     * never ends; -2 keeps what there is. Without {@code service} the service is taken away.
     */
    record SaveCustomer(String id, String name, long rate, long bytes, long minutes, boolean service)
            implements ScreenAction {
    }

    /** Undoes taking service away: the limits as they were, ending {@code minutes} from now (0 never). */
    record RestoreCustomer(String id, String name, long down, long up, long bytes, long minutes)
            implements ScreenAction {
    }

    record SetAccessRules(boolean open, String portal, List<String> free) implements ScreenAction {
    }

    record Trust(String router, boolean trusted) implements ScreenAction {
    }

    /** An empty password removes it. */
    record SetPassword(String password) implements ScreenAction {
    }

    /**
     * Undoes a {@link ForgetDevice} in one change. The device need not be there now: forgetting one which has left
     * removes it from the list.
     */
    record RestoreDevice(String id, String name, String reserved, boolean blocked) implements ScreenAction {
    }

    /** What the network suggests to phones and browsers; empty strings suggest nothing. */
    record SetSuggestions(String home, String search, String directory) implements ScreenAction {
    }

    /** Offers transit to a neighbouring router, or changes the offer. Rate 0 and allowance -1 are unlimited. */
    record OfferTransit(String router, long rate, long allowance) implements ScreenAction {
    }

    enum TransitStep {
        SUSPEND, RESUME, REMOVE, ACCEPT, DECLINE
    }

    record ChangeTransit(String router, TransitStep step) implements ScreenAction {
    }

    /** Whether routers without an agreement are refused; false follows the default plan. */
    record SetTransitPolicy(boolean agreementsOnly) implements ScreenAction {
    }

    /** Access by key, or by the carriers a mast leases to. */
    record SetAccess(boolean carriers) implements ScreenAction {
    }

    record SetLease(String carrier, long rate, long allowance) implements ScreenAction {
    }

    enum LeaseStep {
        SUSPEND, RESUME, REMOVE
    }

    record ChangeLease(String carrier, LeaseStep step) implements ScreenAction {
    }

    /** {@code wan} is the side of a home router's outside port, or -1 for whichever reaches a terminal. */
    record SetRole(String role, int wan) implements ScreenAction {
    }

    record AddForward(String proto, int first, int last, String to, int toPort, String name) implements ScreenAction {
    }

    record RemoveForward(String proto, int first) implements ScreenAction {
    }

    /** The provider's number, or empty for none. */
    record SetProvider(String asn) implements ScreenAction {
    }

    /** Allows or refuses what a computer asks for. */
    record Answer(int computer, boolean allow) implements ScreenAction {
    }

    record RemoveComputer(int computer) implements ScreenAction {
    }

    /** Starts a cable tap; empty strings and port 0 copy everything. */
    record TapStart(String proto, String host, int port) implements ScreenAction {
    }

    record TapStop() implements ScreenAction {
    }

    record RelayShowKey() implements ScreenAction {
    }

    record RelayHideKey() implements ScreenAction {
    }

    /** Makes the relay's key, or replaces it. */
    record RelayNewKey() implements ScreenAction {
    }

    record RelayAttached(boolean on) implements ScreenAction {
    }

    record RelayOutput(int side, int power) implements ScreenAction {
    }

    /** Whether a router or switch holds new devices back until they are let in. */
    record SetApproval(boolean on) implements ScreenAction {
    }

    /** Lets a waiting device in. */
    record ApproveDevice(String id) implements ScreenAction {
    }

    /** Dismisses a waiting device, or takes back the approval of one. */
    record RefuseDevice(String id) implements ScreenAction {
    }

    /** Switches "Managed by provider" on or off; {@code password} is the home password, or empty to keep it. */
    record SetManaged(boolean on, String password) implements ScreenAction {
    }

    /** The home password of a managed router; never empty. */
    record SetHomePassword(String password) implements ScreenAction {
    }

    /** Forgets that this player has typed the device's password. */
    record LockNow() implements ScreenAction {
    }
}
