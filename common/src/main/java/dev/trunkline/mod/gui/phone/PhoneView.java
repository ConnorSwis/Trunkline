package dev.trunkline.mod.gui.phone;

import java.util.List;

/**
 * What a cellphone's screen shows. Strings are never null ("" means none) and text which came from other
 * players or servers has had formatting codes removed: the screen draws it as literal text only.
 */
public record PhoneView(String phone, String number, String domain, String exchange, boolean registered,
        boolean online, String address, String network, String kind, int signal, String carrier, int unread, CallRow call,
        String signup, int ringtone, boolean silent, int wallpaper, List<ContactRow> contacts,
        List<RecentRow> recents, List<TextRow> texts,
        List<BookmarkRow> bookmarks, List<NetworkRow> networks, List<KnownRow> known, boolean manual,
        boolean openNetworks, WebRow web, List<String> sites,
        ConfirmRow confirm, List<String> trusted,
        String portal, CallViews.CallsRow calls, CallViews.PrefsRow prefs) {

    /** No call: {@code callId} is "". */
    public record CallRow(String state, String callId, String peer, String name, String address, boolean outgoing,
            boolean muted, boolean speaker, boolean consented, int seconds, String voice, String reason,
            boolean verified) {
        public static final CallRow NONE =
                new CallRow("", "", "", "", "", false, false, false, false, 0, "", "", false);

        public boolean present() {
            return !callId.isEmpty();
        }

        /** The same call, ignoring how long it has been running. */
        public CallRow timeless() {
            return new CallRow(state, callId, peer, name, address, outgoing, muted, speaker, consented, 0, voice,
                    reason, verified);
        }
    }

    public record ContactRow(int id, String name, String number, String note) {
    }

    public record RecentRow(int id, String peer, String name, boolean outgoing, boolean answered, long at,
            int seconds, boolean verified, String reason) {
    }

    /**
     * A received text, or ({@code failed}) one which did not go out; {@code peer} is the other side's number and
     * {@code name} the contact's, or "". {@code verified}: the exchange proved the sender.
     */
    public record TextRow(int key, String peer, String name, String text, long at, boolean unread, boolean failed,
            String error, boolean verified, String address) {
    }

    public record BookmarkRow(int id, String title, String url) {
    }

    /** {@code ref} names the network in {@code Join}; {@code known} is the id of its {@link KnownRow}, or 0. */
    /** {@code carriers}: why a network for customers of carriers does not take this phone, "" otherwise. */
    public record NetworkRow(String ref, String ssid, String kind, boolean locked, boolean joined, String carrier,
            int signal, int known, String carriers) {
    }

    /** A remembered network. {@code password}: one is saved; it is never sent. */
    public record KnownRow(int id, String ssid, String kind, boolean password, boolean auto, boolean changed,
            boolean inRange, boolean connected, int signal) {
    }

    /**
     * What the phone was asked to confirm, or {@link #NONE}: {@code state} is "loading", "ready", "sending", "done"
     * or "failed" ({@code code} says why). {@code domain} is the installed app's, never anything the site said.
     * {@code pin}: one is set; {@code pinWait}: seconds until it may be tried again.
     */
    public record ConfirmRow(String state, String id, String name, String domain, String text, int left, String answer,
            String code, boolean pin, int pinWait) {
        public static final ConfirmRow NONE = new ConfirmRow("", "", "", "", "", 0, "", "", false, 0);

        public ConfirmRow timeless() {
            return new ConfirmRow(state, id, name, domain, text, 0, answer, code, pin, Math.min(1, pinWait));
        }
    }

    /** An authority which vouches for the page; its {@code name} for the site is told only if it is trusted. */
    public record VoucherRow(String authority, String name, boolean trusted) {
    }

    public record SpanRow(String text, String link) {
    }

    public record BlockRow(String kind, List<SpanRow> spans, List<List<String>> rows, int width,
            List<String> text, List<String> fg, List<String> bg, int form, int field) {
    }

    public record OptionRow(String value, String label) {
    }

    public record FieldRow(String name, String type, String value, String label, List<OptionRow> options,
            boolean checked) {
    }

    /** {@code action} is that of a phone action's form, as filled in, and "" for a form which goes to its site. */
    public record FormRow(List<FieldRow> fields, String action) {
        public FormRow(List<FieldRow> fields) {
            this(fields, "");
        }
    }

    /** An open tab; {@code title} and {@code address} are "" on the start page. */
    public record TabRow(int id, String title, String address, boolean secure) {
    }

    /** A recently visited page. */
    public record VisitRow(String url, String title) {
    }

    public record WebRow(String address, String title, String error, int status, boolean loading, boolean canBack,
            boolean canForward, List<BlockRow> blocks, List<FormRow> forms, String securePage,
            List<VoucherRow> vouchers, int tab, List<TabRow> tabs, List<VisitRow> recent, String app,
            int answered, int allowed, String screen) {
        public WebRow(String address, String title, String error, int status, boolean loading, boolean canBack,
                boolean canForward, List<BlockRow> blocks, List<FormRow> forms, String securePage,
                List<VoucherRow> vouchers, int tab, List<TabRow> tabs, List<VisitRow> recent, String app) {
            this(address, title, error, status, loading, canBack, canForward, blocks, forms, securePage, vouchers,
                    tab, tabs, recent, app, 0, -1, "");
        }

        public WebRow(String address, String title, String error, int status, boolean loading, boolean canBack,
                boolean canForward, List<BlockRow> blocks, List<FormRow> forms, String securePage,
                List<VoucherRow> vouchers, int tab, List<TabRow> tabs, List<VisitRow> recent, String app,
                int answered) {
            this(address, title, error, status, loading, canBack, canForward, blocks, forms, securePage, vouchers,
                    tab, tabs, recent, app, answered, -1, "");
        }

        /**
         * {@code app} is the name of the installed app shown full screen, or "". {@code answered} counts the
         * forms of this tab which a page answered. {@code allowed} holds the permissions of the installed app whose
         * page this is, or -1; {@code screen} names the {@code <section>} shown.
         */
        public static final WebRow NONE =
                new WebRow("", "", "", 0, false, false, false, List.of(), List.of(), "", List.of(),
                        0, List.of(), List.of(), "");

        /**
         * Whether the page on screen came over a proven connection. {@code securePage} is its address, while
         * {@code address} may already name the page being fetched.
         */
        public boolean secure() {
            return !securePage.isEmpty();
        }
    }

    public PhoneView withoutSeconds() {
        return new PhoneView(phone, number, domain, exchange, registered, online, address, network, kind, signal,
                carrier, unread, call.timeless(), signup, ringtone, silent, wallpaper, contacts, recents, texts,
                bookmarks, networks, known, manual, openNetworks, web, sites, confirm.timeless(),
                trusted, portal, calls, prefs);
    }
}
