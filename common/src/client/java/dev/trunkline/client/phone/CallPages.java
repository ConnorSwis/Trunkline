package dev.trunkline.client.phone;

import dev.trunkline.client.ui.Btn;
import dev.trunkline.client.ui.Icon;
import dev.trunkline.client.ui.Theme;
import dev.trunkline.mod.gui.phone.CallViews;
import dev.trunkline.mod.gui.phone.PhoneAction;
import dev.trunkline.mod.gui.phone.PhoneView;
import io.wispforest.owo.ui.container.Containers;
import io.wispforest.owo.ui.container.FlowLayout;
import io.wispforest.owo.ui.core.HorizontalAlignment;
import io.wispforest.owo.ui.core.Insets;
import io.wispforest.owo.ui.core.Sizing;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;

import static dev.trunkline.client.phone.PhoneShell.GREEN;
import static dev.trunkline.client.phone.PhoneShell.RED;
import static dev.trunkline.client.phone.PhoneShell.lit;
import static dev.trunkline.client.phone.PhoneShell.say;

/**
 * The call page of both phones. The page stays calm: mute, speaker, hold, keypad and hang up are in the footer,
 * everything else is behind "More". A waiting caller or a question to connect takes the footer over. Every button
 * names the call it was drawn for, so a click about a call which has changed meanwhile is refused.
 */
final class CallPages {
    private static final int GREY = 0xFF4A5670;
    private static final int AMBER = 0xFFB98A2A;

    private final PhoneShell shell;
    private final Map<String, String> picked = new HashMap<>();
    private Set<String> asked = Set.of();
    /** The call which was put aside to talk to somebody before transferring it. */
    private String transferring = "";

    CallPages(PhoneShell shell) {
        this.shell = shell;
    }

    /** True when somebody new wants an answer, so that the call page should come to the front. */
    boolean news(CallViews.CallsRow calls) {
        var now = new HashSet<String>();
        calls.lines().stream().filter(l -> l.state().equals("ringing_in")).forEach(l -> now.add(l.callId()));
        calls.offers().forEach(o -> now.add(o.offerId()));
        boolean news = !asked.containsAll(now);
        asked = now;
        return news;
    }

    private Component who(CallViews.LineRow line) {
        // A caller nobody vouches for is never called by a contact's name.
        if (!line.outgoing() && !line.verified()) return say("caller.unverified", lit(shell.shown(line.peer())));
        return lit(line.name().isEmpty() ? shell.shown(line.peer()) : line.name());
    }

    void build(FlowLayout body, PhoneView.CallRow call, String name, CallViews.CallsRow calls) {
        var front = line(calls, call.callId());
        var offer = calls.offers().isEmpty() ? null : calls.offers().getFirst();
        var waiting = calls.lines().stream().filter(l -> l.state().equals("ringing_in") && l.waiting()).findFirst()
                .orElse(null);
        boolean hosting = front != null && front.hosting() && front.conference();
        // A question or a second caller needs the room: the big icon and the timer make way for the words.
        boolean asking = offer != null || waiting != null;
        // On the short desk phone a question, a queue or a menu says who it is from: the number and timer above
        // would push it onto a second page.
        boolean said = offer != null || front != null && (front.position() >= 0 || !front.menu().isEmpty());
        if (!(shell.paged() && said && PhoneShell.ongoing(call))) {
            header(body, call, name, hosting, asking && PhoneShell.ongoing(call));
        }
        if (!PhoneShell.ongoing(call)) {
            ended(body, call);
            return;
        }
        if (!calls.notice().isEmpty()) {
            body.child(words(say("call.joined", lit(calls.notice())), Theme.GOOD));
        }
        if (!call.voice().isEmpty() && !call.voice().equals("ready")) {
            body.child(words(say("call.voice." + call.voice(), PhoneShell.voiceKey()), Theme.WARN));
        }
        if (offer != null) {
            offered(body, offer);
            return;
        }
        if (PhoneShell.ringingIn(call)) {
            body.child(words(say("call.consent"), Theme.MUTED));
            shell.pin(big("answer", Parts.Art.of(Icon.PHONE), say("call.accept"), GREEN,
                    new PhoneAction.Answer(call.callId())));
            shell.pin(big("decline", Parts.Art.of(Icon.CLOSE), say("call.decline"), RED,
                    new PhoneAction.Decline(call.callId())));
            return;
        }
        if (waiting != null) {
            var card = PhoneShell.card();
            card.child(words(say("call.waiting"), Theme.MUTED));
            card.child(words(who(waiting), Theme.TEXT));
            body.child(card);
            shell.pin(big("waiting-hold", Parts.Art.of(Icon.PHONE), say("call.hold_answer"), GREEN,
                    new PhoneAction.Answer(waiting.callId())));
            shell.pin(big("waiting-end", Parts.Art.of(Icon.PHONE), say("call.end_answer"), AMBER,
                    new PhoneAction.AnswerEnd(waiting.callId())));
            shell.pin(big("waiting-decline", Parts.Art.of(Icon.CLOSE), say("call.decline"), RED,
                    new PhoneAction.Decline(waiting.callId())));
            return;
        }
        if (front != null) exchange(body, front);
        if (front != null && front.held()) body.child(words(say("call.held"), Theme.WARN));
        else if (front != null && front.heldByPeer()) body.child(words(say("call.held_by_peer"), Theme.WARN));
        if (front != null && front.congested()) body.child(words(say("call.congested"), Theme.WARN));
        if (front != null && !front.transfer().isEmpty()) {
            body.child(words(say("call.transfer." + front.transfer()), Theme.WARN));
        }
        members(body, calls, front, hosting);
        if (!hosting) {
            for (var other : calls.lines()) {
                if (other.callId().equals(call.callId())) continue;
                if (other.held() && other.state().equals("active")) {
                    var row = new Parts.Row(who(other), () -> shell.send(new PhoneAction.Unhold(other.callId())));
                    row.art(Parts.Art.of(Icon.PHONE), AMBER).subtitle(say("call.on_hold_tap"));
                    row.id("swap");
                    body.child(row);
                }
            }
        }
        Parts.Big resume = null;
        if (!call.consented()) {
            body.child(words(say("call.mic_closed"), Theme.WARN));
            resume = big("resume", Parts.Art.of(PixelIcons.MIC), say("call.resume"), GREEN,
                    new PhoneAction.Resume(call.callId()));
            if (!shell.paged()) shell.pin(resume);
        }
        var mute = big("mute", Parts.Art.of(PixelIcons.MIC), say(call.muted() ? "call.unmute" : "call.mute"),
                call.muted() ? AMBER : GREY, new PhoneAction.Mute(call.callId(), !call.muted()));
        mute.tooltip(say("call.mute.tip"));
        var speaker = big("speaker", Parts.Art.of(PixelIcons.SPEAKER),
                say(call.speaker() ? "call.speaker_on" : "call.speaker"), call.speaker() ? GREEN : GREY,
                new PhoneAction.Speaker(call.callId(), !call.speaker()));
        speaker.tooltip(say("call.speaker.tip"));
        // A closed microphone has nothing to mute, and the desk phone has no line to spare.
        shell.pin(PhoneShell.columns(shell.paged() && resume != null ? resume : mute, speaker));
        if (call.state().equals("active") && front != null) controls(calls, front, hosting);
        shell.pin(big("hangup", Parts.Art.of(Icon.CLOSE), say(hosting ? "call.end_all" : "call.hang_up"), RED,
                hosting ? new PhoneAction.EndAll(call.callId()) : new PhoneAction.HangUp(call.callId())));
    }

    private static CallViews.LineRow line(CallViews.CallsRow calls, String callId) {
        return calls.lines().stream().filter(l -> l.callId().equals(callId)).findFirst().orElse(null);
    }

    private static dev.trunkline.client.ui.Txt words(Component text, int colour) {
        return PhoneShell.words(text, colour).centred();
    }

    private Parts.Big big(String id, Parts.Art art, Component label, int colour, PhoneAction action) {
        return shell.big(id, art, label, colour, () -> shell.send(action));
    }

    private void header(FlowLayout body, PhoneView.CallRow call, String name, boolean hosting, boolean compact) {
        boolean claimed = !call.outgoing() && !call.verified();
        var who = claimed || name.isEmpty() ? shell.shown(call.peer()) : name;
        var top = Containers.verticalFlow(Sizing.fill(100), Sizing.content());
        top.gap(4);
        top.padding(Insets.of(4, 2, 0, 0));
        top.horizontalAlignment(HorizontalAlignment.CENTER);
        if (!compact) top.child(new Parts.Live(() -> {
            var key = PhoneShell.ringingIn(call) ? "call.incoming" : call.state().equals("active")
                    ? hosting ? "call.conference" : "call.active" : call.state().equals("busy") ? "call.busy"
                    : call.state().equals("ended") ? "call.ended"
                    : call.state().equals("ringing_out") ? "call.ringing" : "call.calling";
            return say(key);
        }, () -> Theme.MUTED, 1));
        if (!hosting) {
            // A claimed name lends nobody its initial.
            if (!compact && !shell.paged()) {
                var initial = claimed || name.isEmpty() ? "" : name;
                top.child(new Look.Caller(initial, !PhoneShell.ongoing(call) ? 0
                        : PhoneShell.ringingIn(call) ? GREEN
                        : call.state().equals("active") ? 0 : PhoneShell.ACCENT));
            }
            if (claimed) {
                // Wrapped: the number must not be cut off.
                top.child(words(say("caller.claims", lit(who)), Theme.WARN));
            } else {
                top.child(new Parts.Live(() -> call.outgoing() ? lit(who) : say("caller.verified", lit(who)),
                        () -> Theme.TEXT, 2));
            }
        }
        if (call.state().equals("active") && !compact) {
            var time = new Parts.Live(() -> lit(PhoneShell.clock(shell.callSeconds())), () -> Theme.GOOD, 2);
            time.id("call-timer");
            top.child(time);
        }
        body.child(top);
    }

    private void ended(FlowLayout body, PhoneView.CallRow call) {
        if (!call.reason().isEmpty()) body.child(words(PhoneShell.reason(call.reason()), Theme.MUTED));
        if (call.peer().isEmpty()) return;
        var again = big("call-again", Parts.Art.of(Icon.PHONE), say("call.again"), GREEN,
                new PhoneAction.Dial(call.peer()));
        if (!shell.canText()) {
            shell.pin(again);
            return;
        }
        var text = shell.big("call-text", Parts.Art.of(PixelIcons.MESSAGE), say("contact.message"), 0xFF3C8CE0,
                () -> shell.text(call.peer()));
        shell.pin(PhoneShell.columns(text, again));
    }

    /** "Connect or stay": nothing happens to any call until one of these is pressed. */
    private void offered(FlowLayout body, CallViews.OfferRow offer) {
        boolean handover = offer.kind().equals("handover");
        var card = PhoneShell.card();
        // The warning is read before the choice is, however short the screen.
        if (handover && !offer.verified()) card.child(words(say("call.unproved"), Theme.WARN));
        card.child(words(handover ? say("call.handover", lit(shell.shown(offer.to())), lit(shell.shown(offer.by())))
                : say("call.refer", lit(shell.shown(offer.by())), lit(shell.shown(offer.to()))), Theme.TEXT));
        // The warning about a caller who proved nothing matters more than the tip, where only one fits.
        if (!(shell.paged() && handover && !offer.verified())) {
            card.child(words(say("call.connect.tip"), Theme.MUTED));
        }
        body.child(card);
        shell.pin(PhoneShell.columns(big("stay", Parts.Art.of(Icon.CLOSE), say("call.stay"), GREY,
                new PhoneAction.Refuse(offer.offerId())),
                big("connect", Parts.Art.of(Icon.PHONE), say("call.connect"), GREEN,
                        new PhoneAction.Connect(offer.offerId()))));
    }

    /** A queue or a menu of the exchange being called. */
    private void exchange(FlowLayout body, CallViews.LineRow front) {
        if (front.position() >= 0) {
            var card = PhoneShell.card();
            card.child(words(front.position() > 0 ? say("call.queue", front.position()) : say("call.queue.wait"),
                    Theme.TEXT));
            if (!front.queue().isEmpty()) card.child(words(lit(front.queue()), Theme.MUTED));
            body.child(card);
        }
        if (front.menu().isEmpty()) return;
        body.child(words(lit(front.menuText()), Theme.TEXT));
        for (var option : front.menu()) {
            body.child(big("menu-" + option.value(), null, lit(option.value() + "  " + option.label()), GREY,
                    new PhoneAction.Digit(front.callId(), option.value())));
        }
    }

    /** Everybody else in a conference, and who can hear you. */
    private void members(FlowLayout body, CallViews.CallsRow calls, CallViews.LineRow front, boolean hosting) {
        if (hosting) {
            for (var member : calls.lines()) {
                if (!member.hosting()) continue;
                boolean hears = member.state().equals("active") && member.consented() && !member.held()
                        && !member.heldByPeer();
                var row = new Parts.Row(who(member), () -> shell.confirm(say("call.remove.confirm", who(member)),
                        say("call.remove"), () -> shell.send(new PhoneAction.Remove(member.callId()))));
                row.art(Parts.Art.of(Icon.PHONE), hears ? GREEN : GREY).subtitle(say(hears ? "call.hears"
                        : member.state().equals("active") ? "call.hears.not" : "call.ringing"));
                row.id("member-" + member.peer());
                row.tooltip(say("call.remove.tip"));
                body.child(row);
            }
        } else if (front != null && !front.members().isEmpty()) {
            body.child(words(say("call.also_hear"), Theme.MUTED));
            for (var member : front.members()) {
                var row = new Parts.Row(member.verified() ? say("caller.verified", lit(member.name()))
                        : lit(member.name()), null);
                row.art(Parts.Art.of(Icon.PHONE), GREEN).plain();
                // On a line of its own, so that a long name never cuts it off.
                if (!member.verified()) row.subtitle(say("call.unverified"), Theme.WARN);
                body.child(row);
            }
        }
    }

    private void controls(CallViews.CallsRow calls, CallViews.LineRow front, boolean hosting) {
        var hold = front.held()
                ? big("unhold", null, say("call.unhold"), AMBER, new PhoneAction.Unhold(front.callId()))
                : big("hold", null, say("call.hold"), GREY, new PhoneAction.Hold(front.callId()));
        var keypad = shell.big("in-call-keypad", null, say("call.keypad"), GREY, shell::openKeypad);
        keypad.tooltip(say("call.keypad.tip"));
        var more = shell.big("call-more", null, say("call.more"), GREY, () -> more(calls, front, hosting));
        if (hosting) {
            var add = shell.big("add-person", null, say("call.add"), GREY, () -> choose(front.callId(), false));
            shell.pin(PhoneShell.columns(add, more));
            return;
        }
        var put = calls.lines().stream().filter(l -> l.callId().equals(transferring) && l.held()).findFirst()
                .orElse(null);
        if (put != null && !put.callId().equals(front.callId()) && !front.held()) {
            var finish = big("finish-transfer", null, say("call.transfer.finish"), GREEN,
                    new PhoneAction.TransferTo(put.callId(), front.callId()));
            finish.tooltip(say("call.transfer.pair", who(put), who(front)));
            shell.pin(finish);
        }
        shell.pin(PhoneShell.columns(hold, keypad, more));
    }

    /** The calls a conference would join, as the server counts them. */
    private static List<String> joinable(CallViews.CallsRow calls) {
        return calls.lines().stream()
                .filter(l -> l.state().equals("active") && l.consented() && !l.hosting()).map(CallViews.LineRow::callId)
                .toList();
    }

    private void more(CallViews.CallsRow calls, CallViews.LineRow front, boolean hosting) {
        shell.sheet(box -> {
            var other = calls.lines().stream()
                    .filter(l -> !l.callId().equals(front.callId()) && l.state().equals("active")).findFirst()
                    .orElse(null);
            var joining = joinable(calls);
            if (hosting ? !joining.isEmpty() : joining.size() >= 2) {
                box.child(option("join-calls", say("call.join"), () -> shell.send(new PhoneAction.Conference(joining))));
            }
            if (!hosting && other != null && other.held()) {
                var pair = option("connect-calls", say("call.transfer.two"),
                        () -> shell.send(new PhoneAction.TransferTo(other.callId(), front.callId())));
                pair.tooltip(say("call.transfer.pair", who(other), who(front)));
                box.child(pair);
            }
            // Only the host of a conference adds people to it.
            if (!hosting && front.members().isEmpty()) {
                box.child(option("transfer", say("call.transfer"), () -> choose(front.callId(), true)));
                if (other == null) box.child(option("add-person", say("call.add"), () -> choose(front.callId(), false)));
            }
            box.child(shell.button("sheet-ok", say("call.back"), null, Btn.Style.NORMAL, shell::closeSheet));
        });
    }

    private Btn option(String id, Component label, Runnable action) {
        return shell.button(id, label, null, Btn.Style.NORMAL, () -> {
            shell.closeSheet();
            action.run();
        });
    }

    private int pickPage;

    private void choose(String callId, boolean transfer) {
        picked.remove("pick");
        pickPage = 0;
        pick(callId, transfer);
    }

    /** Who to transfer to, or to add: a number typed or tapped. */
    private void pick(String callId, boolean transfer) {
        shell.sheet(box -> {
            box.child(words(say(transfer ? "call.transfer.who" : "call.add.who"), Theme.TEXT));
            var input = shell.field(box, "pick", null, say("dial.tip"), picked, 128, say("dial.hint"), null);
            java.util.function.Consumer<java.util.function.Function<String, PhoneAction>> with = action -> {
                var number = picked.getOrDefault("pick", "").strip();
                if (number.isEmpty()) {
                    shell.toast(say("dial.empty"), false, null);
                    return;
                }
                shell.closeSheet();
                shell.send(action.apply(number));
            };
            if (transfer) {
                box.child(shell.button("transfer-now", say("call.transfer.now"), null, Btn.Style.PRIMARY,
                        () -> with.accept(number -> new PhoneAction.Transfer(callId, number))));
                box.child(shell.button("transfer-talk", say("call.transfer.talk"), null, Btn.Style.NORMAL,
                        () -> with.accept(number -> {
                            transferring = callId;
                            return new PhoneAction.Dial(number);
                        })));
            } else {
                box.child(shell.button("add-now", say("call.add.now"), null, Btn.Style.PRIMARY,
                        () -> with.accept(number -> new PhoneAction.Invite(callId, number))));
            }
            box.child(shell.button("sheet-no", Theme.t("cancel"), null, Btn.Style.NORMAL, shell::closeSheet));
            var entries = shell.pickList();
            int each = shell.paged() ? 2 : Math.max(1, entries.size());
            int pages = Math.max(1, (entries.size() + each - 1) / each);
            pickPage = Math.clamp(pickPage, 0, pages - 1);
            for (var entry : entries.subList(pickPage * each, Math.min(entries.size(), (pickPage + 1) * each))) {
                var row = new Parts.Row(lit(entry.name()), () -> input.box().setValue(entry.number()));
                row.initial(entry.name()).subtitle(lit(entry.number()));
                row.id("pick-" + entry.number());
                box.child(row);
            }
            if (pages > 1) {
                box.child(dev.trunkline.client.ui.Pager.row("picks", pickPage, pages, PhoneShell.ACCENT, to -> {
                    pickPage = to;
                    pick(callId, transfer);
                }));
            }
        });
    }
}
