package dev.trunkline.mod.gui.phone.page;

import java.util.List;

/**
 * The Apps page and the installed apps of the home screen. Supplier: hosting ({@code WebApps.view}).
 * {@code notices} are sent only while the list is on screen.
 */
public record AppsView(List<App> apps, List<Notice> notices, Offer offer, int unread, String problem,
        List<Offer> sim) implements PageView {
    public AppsView(List<App> apps, List<Notice> notices, Offer offer, int unread, String problem) {
        this(apps, notices, offer, unread, problem, List.of());
    }

    /** {@code icon} is nfp text of at most 16 by 16, or "". */
    public record App(String id, String name, String host, String icon, boolean notices, boolean muted, int unread,
            boolean newOwner, int asks, int allowed, boolean calls, boolean texts) {
        public App(String id, String name, String host, String icon, boolean notices, boolean muted, int unread,
                boolean newOwner) {
            this(id, name, host, icon, notices, muted, unread, newOwner, 0, 0, false, false);
        }
    }

    /** {@code app} is the {@link App#id}. */
    public record Notice(int key, String app, String title, String body, String path, long at) {
    }

    /**
     * A manifest waiting for the holder's consent; {@code host} "" when there is none. {@code from} is the host of
     * the page which offered it, {@code installed} says that this would update an app the phone has.
     */
    public record Offer(String host, String name, boolean wantsNotify, String icon, String from, boolean installed,
            int asks) {
        public static final Offer NONE = new Offer("", "", false, "", "", false, 0);

        public Offer(String host, String name, boolean wantsNotify, String icon, String from, boolean installed) {
            this(host, name, wantsNotify, icon, from, installed, 0);
        }
    }

    public static final AppsView EMPTY = new AppsView(List.of(), List.of(), Offer.NONE, 0, "");
}
