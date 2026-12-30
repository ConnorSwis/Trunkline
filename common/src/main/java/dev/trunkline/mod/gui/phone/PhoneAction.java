package dev.trunkline.mod.gui.phone;

import java.util.List;

/**
 * Everything a phone screen can ask for. Each one is a click or key press of the player at the screen; the server
 * checks it again. {@code Answer}, {@code Resume} and {@code Dial} open the player's microphone.
 */
public sealed interface PhoneAction {
    /** Which app is on screen and, in Messages, whose conversation; decides what the server sends. */
    record Watch(String app, String peer) implements PhoneAction {
    }

    record Close() implements PhoneAction {
    }

    /** The banner's key on a question which is answered only on the open phone: shows the phone. */
    record Show() implements PhoneAction {
    }

    /** The home screen's Web icon: the browser with its bar, whatever app the tab was last showing full screen. */
    record Browser() implements PhoneAction {
    }

    record Dial(String target) implements PhoneAction {
    }

    record Answer(String callId) implements PhoneAction {
    }

    record Decline(String callId) implements PhoneAction {
    }

    record Resume(String callId) implements PhoneAction {
    }

    record HangUp(String callId) implements PhoneAction {
    }

    /** Answers a waiting call and ends the one up; {@code Answer} holds it instead. */
    record AnswerEnd(String callId) implements PhoneAction {
    }

    record Hold(String callId) implements PhoneAction {
    }

    /** Takes a held call to the front; the one in front is held. */
    record Unhold(String callId) implements PhoneAction {
    }

    /** Ends the conference this phone hosts. */
    record EndAll(String callId) implements PhoneAction {
    }

    /** Transfer now: ask the other side of {@code callId} to call {@code target}. */
    record Transfer(String callId, String target) implements PhoneAction {
    }

    /** Transfer after talking: connect {@code callId} with whoever is on {@code otherId}. */
    record TransferTo(String callId, String otherId) implements PhoneAction {
    }

    record Connect(String offerId) implements PhoneAction {
    }

    /** "Stay". */
    record Refuse(String offerId) implements PhoneAction {
    }

    /** {@code callIds} are the calls shown as joining. */
    record Conference(List<String> callIds) implements PhoneAction {
    }

    record Invite(String callId, String target) implements PhoneAction {
    }

    record Remove(String callId) implements PhoneAction {
    }

    record Digit(String callId, String digit) implements PhoneAction {
    }

    record Block(String number, boolean on) implements PhoneAction {
    }

    record Disturb(boolean dnd) implements PhoneAction {
    }

    record ForwardCalls(String to, int mode) implements PhoneAction {
    }

    record SeenMissed() implements PhoneAction {
    }

    record Mute(String callId, boolean on) implements PhoneAction {
    }

    record Speaker(String callId, boolean on) implements PhoneAction {
    }

    record Send(String to, String text) implements PhoneAction {
    }

    record DeleteMessage(int key) implements PhoneAction {
    }

    /** Id 0 makes a new contact. */
    record SaveContact(int id, String name, String number, String note) implements PhoneAction {
    }

    record DeleteContact(int id) implements PhoneAction {
    }

    record DeleteRecent(int id) implements PhoneAction {
    }

    record ClearRecents() implements PhoneAction {
    }

    /** {@code network} is a row's {@code ref}, or "" for whichever network of this name the key fits. */
    record Join(String network, String ssid, String key) implements PhoneAction {
        public Join(String ssid, String key) {
            this("", ssid, key);
        }
    }

    /** Ends a choice made by hand: the phone picks a network itself again. */
    record Leave() implements PhoneAction {
    }

    record ConnectKnown(int id) implements PhoneAction {
    }

    record ForgetNetwork(int id) implements PhoneAction {
    }

    /** Undoes the last {@code ForgetNetwork}. */
    record RestoreNetwork() implements PhoneAction {
    }

    record AutoConnect(int id, boolean on) implements PhoneAction {
    }

    record OpenNetworks(boolean on) implements PhoneAction {
    }

    record SignUp(String exchange, String name) implements PhoneAction {
    }

    record SetNumber(String number, String domain, String exchange, String account, String password)
            implements PhoneAction {
    }

    record RemoveNumber() implements PhoneAction {
    }

    record Settings(int ringtone, boolean silent, int wallpaper) implements PhoneAction {
    }

    record Navigate(String url) implements PhoneAction {
    }

    record Back() implements PhoneAction {
    }

    record Forward() implements PhoneAction {
    }

    record Reload() implements PhoneAction {
    }

    /** Shows the start page in the tab on screen. */
    record StartPage() implements PhoneAction {
    }

    record NewTab() implements PhoneAction {
    }

    record SelectTab(int id) implements PhoneAction {
    }

    record CloseTab(int id) implements PhoneAction {
    }

    record ClearVisited() implements PhoneAction {
    }

    record Value(int field, String value) {
    }

    /** {@code page} is the address of the page the form was filled in on. */
    record Submit(String page, int form, List<Value> values, int submitter) implements PhoneAction {
    }

    /**
     * The holder pressed the button of a location, signal or held item field: the server writes the value into the
     * page, so that the holder can see it before agreeing to send it. {@code page} as in {@link Submit}.
     */
    record Sense(String page, int form, int field) implements PhoneAction {
    }

    /** A link to another {@code <section>} of the page on screen. {@code page} as in {@link Submit}. */
    record AppScreen(String page, String target) implements PhoneAction {
    }

    record Named(String name, String value) {
    }

    /** A tap on a phone action of the installed app's page on screen; {@code fields} are its form's. */
    record AppAct(String page, String action, List<Named> fields) implements PhoneAction {
    }

    record SaveBookmark(int id, String title, String url) implements PhoneAction {
    }

    record MoveBookmark(int id, int by) implements PhoneAction {
    }

    record DeleteBookmark(int id) implements PhoneAction {
    }

    record ClearCookies() implements PhoneAction {
    }

    /** The holder tapped a {@code trunkline:confirm?id=} link of the secure page on screen. */
    record OpenConfirm(String page, String id) implements PhoneAction {
    }

    /**
     * The holder's tap on the confirm sheet of this request. {@code pin} is "" when none is asked. The actions which
     * carry a PIN never print it.
     */
    record AnswerConfirm(String id, boolean yes, String pin) implements PhoneAction {
        @Override
        public String toString() {
            return "AnswerConfirm[id=" + id + ", yes=" + yes + "]";
        }
    }

    /** Sets, changes or (with an empty {@code next}) removes the PIN. */
    record SetPin(String current, String next) implements PhoneAction {
        @Override
        public String toString() {
            return "SetPin[]";
        }
    }

    /** For a forgotten PIN: it goes together with every app's key. */
    record ResetPin() implements PhoneAction {
    }

    record Trust(String authority) implements PhoneAction {
    }

    record Distrust(String authority) implements PhoneAction {
    }

    /** Phone blocks only: what stops other computers from configuring it. Empty removes it. */
    record SetDevicePassword(String password) implements PhoneAction {
    }

    /** Phone blocks only: forgets that this player has typed the phone's password. */
    record LockDevice() implements PhoneAction {
    }

    /** Cellphones only: make the phone new again. The screen asks first. */
    record Reset() implements PhoneAction {
    }
}
