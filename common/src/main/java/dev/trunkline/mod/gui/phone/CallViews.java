package dev.trunkline.mod.gui.phone;

import java.util.List;

/** What both phone screens show beside the call in front; see {@link PhoneView.CallRow}. */
public final class CallViews {
    private CallViews() {
    }

    /** One call of the phone. {@code queue} and {@code menuText} are what an exchange shows before an answer. */
    public record LineRow(String callId, String state, String peer, String name, boolean outgoing, boolean verified,
            boolean consented, boolean held, boolean heldByPeer, boolean waiting, boolean conference,
            boolean hosting, List<MemberRow> members, int position, String queue, String menuText,
            List<PhoneView.OptionRow> menu, String transfer, boolean congested) {
    }

    public record MemberRow(String name, boolean verified) {
    }

    /** "Connect or Stay": {@code kind} is "refer" or "handover". */
    public record OfferRow(String offerId, String kind, String callId, String by, String to, boolean verified,
            String newCallId) {
    }

    /** {@code notice} is the newest announcement, or "". */
    public record CallsRow(List<LineRow> lines, List<OfferRow> offers, String notice) {
        public static final CallsRow NONE = new CallsRow(List.of(), List.of(), "");
    }

    /**
     * A cellphone's own call settings, its count of missed calls and how many text messages it stores (for the About
     * page).
     */
    public record PrefsRow(List<String> blocked, boolean dnd,
            String forwardTo, int forwardMode, boolean forwardConfirmed, int missed,
            int stored) {
    }
}
