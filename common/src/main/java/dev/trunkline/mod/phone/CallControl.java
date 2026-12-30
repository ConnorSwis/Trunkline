package dev.trunkline.mod.phone;

import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.phone.AnswerMode;
import dev.trunkline.core.phone.CallInfo;
import dev.trunkline.core.phone.PhoneNames;
import dev.trunkline.core.phone.PhoneState;
import dev.trunkline.core.phone.Phones;
import dev.trunkline.mod.gui.phone.PhoneAction;
import java.util.List;
import java.util.stream.Collectors;

/**
 * What a person's click on a call does, the same on a cellphone and a phone block. Every click names the call it
 * was made on; one about a call which is gone or has changed returns false and does nothing. Only native actions
 * of the person at the phone may get here: several of these open a microphone.
 */
public final class CallControl {
    private CallControl() {
    }

    /** Whether {@link #apply} knows this action. */
    public static boolean handles(PhoneAction action) {
        return switch (action) {
            case PhoneAction.Dial a -> true;
            case PhoneAction.Answer a -> true;
            case PhoneAction.AnswerEnd a -> true;
            case PhoneAction.Resume a -> true;
            case PhoneAction.Unhold a -> true;
            case PhoneAction.Hold a -> true;
            case PhoneAction.Decline a -> true;
            case PhoneAction.HangUp a -> true;
            case PhoneAction.EndAll a -> true;
            case PhoneAction.Transfer a -> true;
            case PhoneAction.TransferTo a -> true;
            case PhoneAction.Connect a -> true;
            case PhoneAction.Refuse a -> true;
            case PhoneAction.Conference a -> true;
            case PhoneAction.Invite a -> true;
            case PhoneAction.Remove a -> true;
            case PhoneAction.Digit a -> true;
            default -> false;
        };
    }

    /** Whether there is a call with this id. */
    public static boolean has(Phones phones, int host, String callId) {
        return phones.calls(host).stream().anyMatch(c -> c.callId().equals(callId));
    }

    public static boolean apply(Phones phones, int host, PhoneAction action) {
        return switch (action) {
            case PhoneAction.Dial a -> {
                dial(phones, host, a.target());
                yield true;
            }
            case PhoneAction.Answer a -> phones.answer(host, a.callId(), AnswerMode.HOLD_CURRENT);
            case PhoneAction.AnswerEnd a -> phones.answer(host, a.callId(), AnswerMode.END_CURRENT);
            case PhoneAction.Resume a -> phones.confirm(host, a.callId());
            case PhoneAction.Unhold a -> phones.resume(host, a.callId());
            case PhoneAction.Hold a -> phones.hold(host, a.callId());
            case PhoneAction.Decline a -> phones.decline(host, a.callId());
            case PhoneAction.HangUp a -> phones.hangup(host, a.callId());
            case PhoneAction.EndAll a -> {
                if (!has(phones, host, a.callId())) yield false;
                phones.hangup(host);
                yield true;
            }
            case PhoneAction.Transfer a -> phones.transfer(host, a.callId(), a.target());
            case PhoneAction.TransferTo a -> phones.transferTo(host, a.callId(), a.otherId());
            case PhoneAction.Connect a -> phones.connect(host, a.offerId()) != null;
            case PhoneAction.Refuse a -> phones.refuseOffer(host, a.offerId());
            case PhoneAction.Conference a -> {
                var joining = joinable(phones.calls(host));
                // The click names everybody who was on screen: anybody else is not added unseen.
                if (!joining.stream().collect(Collectors.toSet()).equals(a.callIds().stream()
                        .collect(Collectors.toSet()))) {
                    yield false;
                }
                yield phones.conference(host);
            }
            case PhoneAction.Invite a -> has(phones, host, a.callId()) && phones.invite(host, a.target()) != null;
            case PhoneAction.Remove a -> phones.removeMember(host, a.callId());
            case PhoneAction.Digit a -> phones.digit(host, a.callId(), a.digit());
            default -> false;
        };
    }

    /** The calls a conference would join: answered, agreed to and not yet members. */
    public static List<String> joinable(List<CallInfo> calls) {
        return calls.stream().filter(c -> c.state() == PhoneState.ACTIVE && c.consented() && !c.hosting())
                .map(CallInfo::callId).toList();
    }

    /** A call which is up is put on hold first, as on any telephone; it stays held if this person says so. */
    private static void dial(Phones phones, int host, String target) {
        if (PhoneNames.parse(target) == null) {
            throw new NetException("invalid", "dial number, number@domain or ip:10.0.1.7");
        }
        var front = phones.calls(host).stream()
                .filter(c -> c.state() == PhoneState.ACTIVE && !c.held() && !c.hosting()).toList();
        front.forEach(c -> phones.hold(host, c.callId()));
        try {
            phones.dial(host, target, true);
        } catch (NetException e) {
            front.forEach(c -> phones.resume(host, c.callId()));
            throw e;
        }
    }
}
