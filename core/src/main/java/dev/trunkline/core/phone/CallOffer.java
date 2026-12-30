package dev.trunkline.core.phone;

/**
 * A question for the person holding the phone: show <b>Connect</b> ({@link Phones#connect}) and <b>Stay</b>
 * ({@link Phones#refuseOffer}). It lasts 30 s for {@code REFER} and as long as the call rings for
 * {@code HANDOVER}.
 *
 * <p>{@code REFER}: {@code by}, on the call {@code callId}, asks this phone to call {@code to}.
 * {@code HANDOVER}: {@code to} is ringing (call {@code newCallId}) to take over from {@code by}, whose call is
 * {@code callId}; connecting ends that one. {@code verified} is whether {@code to} proved who it is.
 */
public record CallOffer(String offerId, Kind kind, String callId, String by, String to, String display,
        boolean verified, String newCallId) {
    public enum Kind {
        REFER, HANDOVER
    }
}
