package dev.trunkline.mod.cell.web;

import dev.trunkline.core.host.HostStack;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * The tabs of one phone. Only the tab on screen loads; the content of at most {@link #MAX_LOADED} pages is kept,
 * the least recently shown being dropped and fetched again when shown. Cookies and the rate limit are the phone's.
 */
public final class WebTabs {
    public static final int MAX_TABS = 6;
    public static final int MAX_LOADED = 3;
    public static final int MAX_RECENT = 8;

    /** For the tab list; {@code title} and {@code address} are "" on the start page. */
    public record Info(int id, String title, String address, boolean secure) {
    }

    public record Visit(String url, String title) {
    }

    private record Tab(int id, WebBrowser browser) {
    }

    private final CookieJar cookies;
    private final Random random;
    private final OwnerKeys keys;
    private final ArrayDeque<Long> started = new ArrayDeque<>();
    private final List<Tab> tabs = new ArrayList<>();
    /** The most recently shown first; the first is the one on screen. */
    private final ArrayDeque<Tab> used = new ArrayDeque<>();
    private final ArrayDeque<Visit> recent = new ArrayDeque<>();
    private int nextId = 1;
    private WebBrowser.Origin origin;

    public WebTabs(CookieJar cookies, Random random, OwnerKeys keys) {
        this.cookies = cookies;
        this.random = random;
        this.keys = keys;
        add();
    }

    private void add() {
        var browser = new WebBrowser(cookies, random, keys, started);
        browser.onVisit(this::visited);
        browser.origin(origin);
        browser.keeper(keeper);
        var tab = new Tab(nextId++, browser);
        tabs.add(tab);
        show(tab);
    }

    /** Who checks that a site's secure cookies were made under its present owner; for every tab. */
    private java.util.function.Function<String, WebApps.Kept> keeper;

    public void keeper(java.util.function.Function<String, WebApps.Kept> kept) {
        this.keeper = kept;
        tabs.forEach(t -> t.browser().keeper(kept));
    }

    public void origin(WebBrowser.Origin origin) {
        this.origin = origin;
        tabs.forEach(t -> t.browser().origin(origin));
    }

    private void visited(WebPage page) {
        recent.removeIf(v -> v.url().equals(page.url()));
        recent.addFirst(new Visit(page.url(), page.title()));
        while (recent.size() > MAX_RECENT) recent.removeLast();
    }

    private void show(Tab tab) {
        var before = used.peekFirst();
        if (before != null && before != tab) before.browser().suspend();
        used.remove(tab);
        used.addFirst(tab);
        int kept = 0;
        for (var other : used) {
            if (other == tab) continue;
            // One place is for the page on screen, loaded or loading.
            if (other.browser().loaded() && ++kept >= MAX_LOADED) other.browser().unload();
        }
    }

    private Tab find(int id) {
        return tabs.stream().filter(t -> t.id() == id).findFirst().orElse(null);
    }

    public WebBrowser active() {
        return used.getFirst().browser();
    }

    public int activeId() {
        return used.getFirst().id();
    }

    /** A new tab on the start page; false if there are {@link #MAX_TABS} already. */
    public boolean open() {
        if (tabs.size() >= MAX_TABS) return false;
        add();
        return true;
    }

    public void select(int id, HostStack host, long now) {
        var tab = find(id);
        if (tab == null) return;
        show(tab);
        tab.browser().wake(host, now);
    }

    /** Closing the last tab leaves a new one on the start page. */
    public void close(int id, HostStack host, long now) {
        var tab = find(id);
        if (tab == null) return;
        boolean shown = used.peekFirst() == tab;
        tab.browser().cancel();
        tabs.remove(tab);
        used.remove(tab);
        if (tabs.isEmpty()) {
            add();
        } else if (shown) {
            var next = used.getFirst();
            show(next);
            next.browser().wake(host, now);
        }
    }

    /** The phone went off: nothing keeps loading. */
    public void suspend() {
        active().suspend();
    }

    public List<Info> list() {
        return tabs.stream().map(t -> {
            var browser = t.browser();
            if (browser.atStart()) return new Info(t.id(), "", "", false);
            var page = browser.shown();
            var address = browser.address();
            return new Info(t.id(), page == null ? "" : page.title(), address,
                    address.startsWith("https:") && (page == null || page.error() == null));
        }).toList();
    }

    /** How many tabs hold the content of a page. */
    public int loadedPages() {
        return (int) tabs.stream().filter(t -> t.browser().loaded()).count();
    }

    public List<Visit> recent() {
        return List.copyOf(recent);
    }

    public void clearRecent() {
        recent.clear();
    }

    /**
     * The address of the page on screen if it is a secure page which really carries the link
     * {@code trunkline:join?code=} with this code ("Set up this phone"), else null. Pages of other tabs never count.
     */
    public String joinTarget(String code) {
        return offering("trunkline:join?code=" + code);
    }

    /** {@link #joinTarget} for notices for an account: {@code trunkline:notify?code=}. */
    public String noticeTarget(String code) {
        return offering("trunkline:notify?code=" + code);
    }

    private String offering(String wanted) {
        var page = active().shown();
        if (page == null || page.error() != null || !page.url().startsWith("https:")
                || page.blocks().stream().flatMap(b -> b.spans().stream()).noneMatch(s -> wanted.equals(s.link()))) {
            return null;
        }
        return page.url();
    }
}
