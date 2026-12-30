package dev.trunkline.mod.cell;

import dev.trunkline.core.phone.PhoneNames;
import dev.trunkline.core.phone.PhoneState;
import dev.trunkline.core.phone.PhoneStatus;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** The decisions of {@link CellService} which need no running server. */
public final class CellRules {
    /** How long a creative player's phone stays on while the server cannot see it. */
    static final int LINGER_TICKS = 200;

    /** A carried phone: {@code inCall} and {@code running} as of the tick before. */
    record Seat<O>(UUID phone, O owner, boolean inCall, boolean running) {
    }

    private CellRules() {
    }

    /**
     * What the banner calls whoever is ringing or texting: a saved contact's name alone, or else the number. A name
     * the sender chose for itself is never shown as if it were one of ours. Network addresses of exchange numbers
     * are not shown.
     */
    static String banner(PhoneData data, String identity, boolean verified) {
        if (identity == null) return "";
        if (verified) return "\u2713 " + banner(data, identity);
        // Never a contact's name: that is just what the caller claims to be.
        var number = data.normalise(identity);
        return "Unverified: claims to be " + (number.length() > 32 ? number.substring(0, 29) + "..." : number);
    }

    static String banner(PhoneData data, String identity) {
        if (identity == null) return "";
        var name = data.nameOf(identity);
        var domain = data.domain() == null ? "" : data.domain();
        var shown = name != null ? name : stranger(data.normalise(identity), domain);
        return shown.length() > 32 ? shown.substring(0, 29) + "..." : shown;
    }

    /**
     * How somebody who is not a contact is shown. A number is shown as it is. An account which is a word, without
     * its domain, would read like a contact's name, so the domain is put back; what is no identity at all is not
     * repeated.
     */
    public static String stranger(String identity, String domain) {
        var parsed = PhoneNames.parse(identity);
        if (parsed == null) return "Unknown number";
        if (parsed.address() != null || parsed.domain() != null || parsed.number().matches("[0-9*#+]+")) {
            return identity;
        }
        return identity + "@" + (domain == null || domain.isEmpty() ? "?" : domain);
    }

    /**
     * Whether a new call id on an unanswered outgoing call is that same call: both phones dialled each other and
     * this one gave up its id, going straight to talking without ringing.
     */
    static boolean sameCall(boolean outgoing, boolean answered, PhoneStatus status) {
        return outgoing && !answered && status.state() == PhoneState.ACTIVE && "in".equals(status.direction())
                && status.consented();
    }

    /**
     * Which phones run, given in inventory order: at most {@code max} per owner, those in a call first, then
     * those already on, so that moving items about does not cut anybody off.
     */
    static <O> Set<UUID> choose(List<Seat<O>> seats, int max) {
        var counts = new java.util.HashMap<O, Integer>();
        var out = new LinkedHashSet<UUID>();
        var ranked = new java.util.ArrayList<>(seats);
        ranked.sort(java.util.Comparator.comparingInt((Seat<O> s) -> s.inCall() ? 0 : s.running() ? 1 : 2));
        for (var seat : ranked) {
            if (counts.merge(seat.owner(), 1, Integer::sum) <= max) out.add(seat.phone());
        }
        return out;
    }

    /** {@code missingSince} is the tick the server last lost sight of the phone, or -1. */
    static boolean lingers(boolean creative, long missingSince, long now) {
        // The creative inventory keeps the stack on the cursor to itself.
        return creative && now - missingSince < LINGER_TICKS;
    }
}
