package dev.trunkline.mod.gui.phone.page;

/** Supplier: hosting ({@code WebApps.act}). Nothing here can confirm anything. */
public sealed interface AppsAction {
    /**
     * "Install" on the padlock sheet, or a {@code trunkline:install} link, of the secure page on screen. {@code app}
     * is the host whose app the link names, "" for the page's own; {@code then} is the path the page wants opened
     * after the holder's answer, or "".
     */
    record Look(String page, String app, String then) implements AppsAction {
        public Look(String page) {
            this(page, "", "");
        }
    }

    /** {@code allow}: the permissions switched on, of those the sheet listed ({@code PhoneTools}). */
    record Take(String host, boolean notices, int allow) implements AppsAction {
        public Take(String host, boolean notices) {
            this(host, notices, -1);
        }
    }

    /** Switches one permission of an installed app. */
    record Allow(String id, int permission, boolean on) implements AppsAction {
    }

    /** Opens this app for calls ({@code kind} "calls") or for texts ("texts"), or stops doing so. */
    record Default(String id, String kind, boolean on) implements AppsAction {
    }

    /** "Install" on the Hello page: every app the SIM offered which has been looked at. */
    record TakeSim() implements AppsAction {
    }

    record DismissSim() implements AppsAction {
    }

    record Dismiss() implements AppsAction {
    }

    record Open(String id) implements AppsAction {
    }

    record Set(String id, boolean notices, boolean muted) implements AppsAction {
    }

    record Remove(String id) implements AppsAction {
    }

    record OpenNotice(int key) implements AppsAction {
    }

    /** 0 clears all. */
    record ClearNotice(int key) implements AppsAction {
    }

    /** A {@code trunkline:notify?code=} link of the secure page on screen: notices for an account. */
    record Link(String page, String code) implements AppsAction {
        @Override
        public String toString() {
            return "Link[page=" + page + "]";
        }
    }
}
