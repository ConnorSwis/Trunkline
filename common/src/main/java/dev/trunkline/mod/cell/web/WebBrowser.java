package dev.trunkline.mod.cell.web;

import dev.trunkline.core.host.HostStack;
import dev.trunkline.core.host.InterfaceInfo;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.function.Consumer;

/**
 * The browser of one phone: the current page, history, and at most one page being fetched, with redirects,
 * pictures, cookies, and limits on size, time and rate. Single threaded: the server thread drives it.
 */
public final class WebBrowser {
    public static final int MAX_PAGE = 64 * 1024;
    public static final int TIMEOUT_TICKS = 300;
    public static final int MAX_REDIRECTS = 5;
    public static final int PAGES_PER_WINDOW = 10;
    public static final int RATE_WINDOW_TICKS = 200;
    private static final int MAX_HISTORY = 30;
    /** Times a page may reload itself before somebody has to do something: the screen may well be shut. */
    public static final int MAX_REFRESHES = 20;
    private static final int TICKS_PER_SECOND = 20;

    private record Request(WebUrl url, boolean post, byte[] body) {
    }

    /**
     * Told of every secure exchange once the owner key of the site is proven; true means that the host's cookies
     * were made for another owner and are dropped before anything is sent.
     */
    public interface Origin {
        boolean proven(String host, String keyHash, boolean holdsCookies);
    }

    private Origin origin;
    /** What stands above a kept page. */
    static final String KEPT = "Saved copy. The site cannot be reached.";
    /** The kept start pages of installed apps, for when the site cannot be reached. */
    private java.util.function.Function<String, WebApps.Kept> keeper;
    /** The {@code <section>} on screen as "name?a=1", "" for the page's first, and those gone through to it. */
    private String screen = "";
    private final ArrayDeque<String> screens = new ArrayDeque<>();
    private static final java.util.Set<String> UNREACHED = java.util.Set.of("timeout", "no_address", "link_down",
            "not_found", "refused", "host_down", "no_route", "unreachable", "restricted");
    /** Sensed values written so far: each gets a serial of its own. */
    private int offers;

    private final CookieJar cookies;
    private final Random random;
    private final OwnerKeys keys;
    /** When pages were started: shared by the tabs of one phone, so the limit is the phone's. */
    private final ArrayDeque<Long> started;
    private Consumer<WebPage> visited = page -> {
    };
    /** The start page is shown over whatever is in the history. */
    private boolean atStart;
    /** A load cut short because the tab left the screen, to be made when it is shown again. */
    private Request pending;
    private int pendingReplace;
    private final List<Request> history = new ArrayList<>();
    private int position = -1;
    private WebPage page;
    /** The owner key proven for the document of {@link #page}, or "". */
    private String pageKey = "";
    private String documentKey = "";
    /** The host of the installed app this tab was opened as, and where its history begins. */
    private String appHost = "";
    private int appFloor;
    /** The address of the error page shown if it is not in the history, else null. */
    private String refused;

    private HostStack host;
    private WebFetch fetch;
    private Request current;
    /** Where the finished page goes: -1 appends to the history. */
    private int replace;
    private long deadline;
    private int redirects;
    private WebUrl fetching;
    /** Forms of this tab which a page answered: a new answer shows its own values, not what was typed. */
    private int answered;
    private boolean sending;
    /** Asked for by the page on screen, or null. */
    private HtmlParser.Refresh refresh;
    private long refreshAt;
    private int refreshes;
    private long lastTick;

    // the page being completed with its pictures
    private HtmlParser.Parsed parsed;
    private List<WebPage.Block> blocks;
    private int status;
    private int image;
    /** Where the document came from, after redirects. */
    private WebUrl document;

    public WebBrowser(CookieJar cookies, Random random) {
        this(cookies, random, new OwnerKeys());
    }

    public WebBrowser(CookieJar cookies, Random random, OwnerKeys keys) {
        this(cookies, random, keys, new ArrayDeque<>());
    }

    WebBrowser(CookieJar cookies, Random random, OwnerKeys keys, ArrayDeque<Long> started) {
        this.started = started;
        this.cookies = cookies;
        this.random = random;
        this.keys = keys;
    }

    /** The last page finished, or null before the first. */
    public WebPage page() {
        return page;
    }

    /** How many forms sent from this tab have been answered with a page. A failed send is not counted. */
    public int answered() {
        return answered;
    }

    /** The page on screen: none while the start page covers it. */
    public WebPage shown() {
        return atStart ? null : page;
    }

    /** True while the start page is what there is to see. */
    public boolean atStart() {
        return atStart || current == null && page == null && position < 0;
    }

    /** The owner key which the page on screen proved, or "" for a page in the open. */
    public String pageKey() {
        return shown() == null ? "" : pageKey;
    }

    /** An app was opened in this tab: called right after {@link #navigate} to its start. */
    public void app(String host) {
        appHost = host;
        appFloor = position + 1;
    }

    /**
     * The host of the app which this tab shows full screen: only while what is on screen and what is loading are
     * secure pages of that app's own host. Else "".
     */
    public String appShown() {
        if (appHost.isEmpty() || atStart || !own(address()) || page != null && current == null
                && page.error() != null) {
            return "";
        }
        return page == null || own(page.url()) ? appHost : "";
    }

    private boolean own(String address) {
        var url = WebUrl.parse(address);
        return url != null && url.secure() && url.port() == 443 && url.host().equals(appHost);
    }

    /** Whether going back stays within the pages seen since the app was opened. */
    public boolean appBack() {
        return !appShown().isEmpty() && (!screens.isEmpty() || canBack() && position > appFloor);
    }

    void origin(Origin origin) {
        this.origin = origin;
    }

    private void proven(String host, String keyHash, boolean holds) {
        if (origin != null && origin.proven(host, keyHash, holds)) cookies.removeHost(host);
    }

    void keeper(java.util.function.Function<String, WebApps.Kept> kept) {
        keeper = kept;
    }

    /** The screen of the page on screen which is shown. */
    public String screen() {
        return screen;
    }

    /** Opens another screen of the page on screen, without asking the site. False if it has none of that name. */
    public boolean toScreen(String target) {
        if (atStart || current != null || page == null || !PhoneFill.hasScreen(page, target)) return false;
        screens.push(screen);
        if (screens.size() > MAX_HISTORY) screens.removeLast();
        screen = target;
        return true;
    }

    /** Shows a kept page as if it had just arrived; false if it cannot be shown. */
    public boolean showKept(WebApps.Kept kept) {
        cancel();
        atStart = false;
        pending = null;
        refresh = null;
        current = new Request(WebUrl.parse(kept.url()), false, null);
        replace = -1;
        return finishKept(kept);
    }

    private boolean finishKept(WebApps.Kept kept) {
        var base = WebUrl.parse(kept.url());
        var html = HtmlParser.parse(new String(kept.html(), StandardCharsets.UTF_8), base);
        if (html.refused()) return false;
        // Said on the page: a person with a signal would otherwise take an old page for the site's answer.
        var blocks = new java.util.ArrayList<WebPage.Block>();
        blocks.add(WebPage.Block.text(WebPage.Kind.TEXT, java.util.List.of(new WebPage.Span(KEPT, null))));
        blocks.addAll(html.blocks());
        finish(new WebPage(kept.url(), 200, html.title().isEmpty() ? base.host() : html.title(), null,
                blocks, html.forms(), html.tools()));
        pageKey = kept.key();
        return true;
    }

    void onVisit(Consumer<WebPage> listener) {
        visited = listener;
    }

    /**
     * Writes a sensed value into a {@link Senses} field of the page on screen, under a new serial. False if there
     * is no such field there.
     */
    public boolean offer(int form, int field, String value) {
        if (atStart || current != null || page == null || form < 0 || form >= page.forms().size()) return false;
        var chosen = page.forms().get(form);
        if (field < 0 || field >= chosen.fields().size()) return false;
        var old = chosen.fields().get(field);
        if (!Senses.is(old.type())) return false;
        var target = PhoneLink.phoneScheme(chosen.action()) ? null : WebUrl.parse(chosen.action());
        if (target == null) return false;
        var site = target.secure() ? target.host() : "http://" + target.host();
        var fields = new ArrayList<>(chosen.fields());
        fields.set(field, new WebPage.Field(old.name(), old.type(), Senses.offered(++offers, site, value),
                old.label(), old.options(), false));
        var forms = new ArrayList<>(page.forms());
        forms.set(form, new WebPage.Form(chosen.action(), chosen.post(), List.copyOf(fields)));
        page = new WebPage(page.url(), page.status(), page.title(), page.error(), page.blocks(), List.copyOf(forms),
                page.tools());
        return true;
    }

    /** Back to the start page; the history stays, and back returns to where the player was. */
    public void showStart() {
        cancel();
        pending = null;
        appHost = "";
        atStart = true;
    }

    /** Stops loading because the page is no longer on screen. A form already sent is not sent again. */
    void suspend() {
        if (current == null) return;
        pending = current.post() ? null : current;
        pendingReplace = replace;
        cancel();
    }

    /** The tab is on screen again: loads what was cut short or dropped, and nothing otherwise. */
    public void wake(HostStack host, long now) {
        refreshes = 0;
        if (atStart || current != null) return;
        if (pending != null) start(host, pending, pendingReplace, now);
        else if (page == null && position >= 0) revisit(host, position, now);
    }

    /** The page's own refresh, if it asks for one, is made now: what it was waiting for has happened. */
    public void hurry() {
        if (refresh != null) refreshAt = lastTick;
    }

    /** Drops the content of the page, to save memory; {@link #wake} fetches it again. */
    void unload() {
        if (current == null && page != null && page.error() == null && position >= 0) page = null;
    }

    boolean loaded() {
        return page != null;
    }

    /** As if {@code next} had just arrived. */
    void accept(WebPage next) {
        atStart = false;
        current = new Request(WebUrl.parse(next.url()), false, null);
        replace = -1;
        finish(next);
    }

    public boolean loading() {
        return current != null;
    }

    /** The URL being loaded, else the one shown, else "". */
    public String address() {
        if (atStart) return "";
        if (current != null) return current.url().toString();
        if (page != null) return page.url();
        return position < 0 ? "" : history.get(position).url().toString();
    }

    public boolean canBack() {
        if (atStart) return page != null || position >= 0;
        if (!screens.isEmpty()) return true;
        return refused == null ? position > 0 : position >= 0;
    }

    public boolean canForward() {
        return !atStart && refused == null && position >= 0 && position < history.size() - 1;
    }

    public void navigate(HostStack host, String text, long now) {
        var url = WebUrl.parse(text);
        refreshes = 0;
        refresh = null;
        if (url == null) {
            cancel();
            atStart = false;
            pending = null;
            page = WebPage.error(clip(text), "invalid", "Enter a site address like example.craft.");
            refused = clip(text);
            return;
        }
        start(host, new Request(url, false, null), -1, now);
    }

    private static String clip(String text) {
        return text == null ? "" : HtmlParser.clean(text, 200);
    }

    public void back(HostStack host, long now) {
        refreshes = 0;
        // From a page which never made it into the history, back is the last one which did.
        if (atStart) {
            atStart = false;
            wake(host, now);
        } else if (!screens.isEmpty()) {
            cancel();
            screen = screens.pop();
        } else if (canBack()) {
            revisit(host, refused == null ? position - 1 : position, now);
        }
    }

    public void forward(HostStack host, long now) {
        refreshes = 0;
        if (canForward()) revisit(host, position + 1, now);
    }

    public void reload(HostStack host, long now) {
        refreshes = 0;
        if (atStart) return;
        if (refused != null) navigate(host, refused, now);
        else if (position >= 0) revisit(host, position, now);
    }

    private void revisit(HostStack host, int index, long now) {
        start(host, history.get(index), index, now);
    }

    /**
     * Submits a form of the current page. Only names which the page has are sent; {@code values} is by field
     * index (checkboxes and radio buttons: non-null means ticked); {@code submitter} is the field index of the
     * pressed button, or -1. Hidden fields keep the server's value.
     */
    public boolean submit(HostStack host, int form, Map<Integer, String> values, int submitter, long now) {
        if (atStart || current != null || page == null || form < 0 || form >= page.forms().size()) return false;
        var chosen = page.forms().get(form);
        var data = new StringBuilder();
        for (int i = 0; i < chosen.fields().size(); i++) {
            var field = chosen.fields().get(i);
            if (field.name().isEmpty()) continue;
            var given = values.get(i);
            String value = switch (field.type()) {
                case "hidden" -> field.value();
                case "submit" -> i == submitter ? field.value() : null;
                case "checkbox", "radio" -> given != null ? field.value() : null;
                case "select" -> given != null && field.options().stream().anyMatch(o -> o.value().equals(given))
                        ? given : field.value();
                // Sent only if what the holder agreed to is still what the server last offered.
                case Senses.LOCATION, Senses.SIGNAL, Senses.ITEM ->
                        given != null && given.equals(Senses.value(field.value())) ? given : "";
                default -> given != null ? given : field.value();
            };
            if (value == null) continue;
            if (value.length() > 2000) return false;
            if (data.length() > 0) data.append('&');
            data.append(URLEncoder.encode(field.name(), StandardCharsets.UTF_8)).append('=')
                    .append(URLEncoder.encode(value, StandardCharsets.UTF_8));
            if (data.length() > 16_000) return false;
        }
        // A phone action is not an address, whatever its letters would parse to.
        if (PhoneLink.phoneScheme(chosen.action())) return false;
        var url = WebUrl.parse(chosen.action());
        if (url == null) return false;
        // What was typed on a secure page is never sent in the open.
        if (!url.secure() && page.url().startsWith("https:")) return false;
        if (!chosen.post()) url = url.withQuery(data.toString());
        refreshes = 0;
        start(host, new Request(url, chosen.post(),
                chosen.post() ? data.toString().getBytes(StandardCharsets.UTF_8) : null), -1, now);
        sending = current != null;
        return true;
    }

    private void start(HostStack host, Request request, int index, long now) {
        cancel();
        atStart = false;
        pending = null;
        refresh = null;
        sending = false;
        this.host = host;
        while (!started.isEmpty() && now - started.peek() >= RATE_WINDOW_TICKS) started.poll();
        if (started.size() >= PAGES_PER_WINDOW) {
            page = WebPage.error(request.url().toString(), "rate_limited",
                    "Too many requests. Wait a few seconds and reload.");
            if (index >= 0) position = index;
            refused = index >= 0 ? null : request.url().toString();
            return;
        }
        started.add(now);
        this.current = request;
        this.replace = index;
        this.redirects = 0;
        this.deadline = now + TIMEOUT_TICKS;
        fetch(request.url(), request.post(), request.body());
    }

    private void fetch(WebUrl url, boolean post, byte[] body) {
        fetching = url;
        int max = parsed == null ? MAX_PAGE : Pictures.MAX_BYTES;
        // Secure cookies wait until the site has proven who owns it.
        fetch = new WebFetch(host, url, post ? "POST" : "GET", body, url.secure() ? null
                : cookies.header(url.host(), url.path(), System.currentTimeMillis() / 1000, false), max, random,
                keys);
        if (url.secure()) {
            fetch.onProven(hash -> {
                proven(url.host(), hash, cookies.holds(url.host()));
                return cookies.header(url.host(), url.path(), System.currentTimeMillis() / 1000, true);
            });
        }
    }

    /** Stops whatever is loading; the page shown stays. */
    public void cancel() {
        if (fetch != null) fetch.close();
        fetch = null;
        current = null;
        parsed = null;
        blocks = null;
    }

    /** True once, when a page has finished loading (or failed). */
    public boolean tick(long now) {
        lastTick = now;
        if (current == null) {
            refreshIfDue(now);
            return false;
        }
        if (now >= deadline) {
            if (parsed != null) return show();
            return failed("timeout");
        }
        fetch.tick(now);
        if (!fetch.done()) return false;
        var response = fetch.response;
        if (response != null) {
            long seconds = System.currentTimeMillis() / 1000;
            // A first cookie: whose it is, is noted.
            if (fetching.secure() && !response.cookies().isEmpty()) {
                proven(fetching.host(), fetch.ownerHash(), true);
            }
            for (var line : response.cookies()) cookies.store(fetching.host(), line, seconds, fetching.secure());
        }
        if (parsed != null) return picture(response);
        if (response == null) return failed(fetch.error);
        var location = response.headers().get("location");
        int code = response.status();
        if (location != null && (code == 301 || code == 302 || code == 303 || code == 307 || code == 308)) {
            var next = fetching.resolve(location);
            if (next == null) return failed("invalid");
            if (fetching.secure() && !next.secure()) return failed("insecure_redirect");
            if (++redirects > MAX_REDIRECTS) return failed("too_many_redirects");
            boolean keep = (code == 307 || code == 308) && current.post();
            // After other redirects the page was fetched with GET, so that a reload does not post again.
            if (!keep) current = new Request(current.url(), false, null);
            fetch(next, keep, keep ? current.body() : null);
            return false;
        }
        return document(response);
    }

    /** Loads what the page asked for, when its time has come and it is still on screen and untouched. */
    private void refreshIfDue(long now) {
        if (refresh == null || atStart || host == null || now < refreshAt || refreshes >= MAX_REFRESHES) return;
        while (!started.isEmpty() && now - started.peek() >= RATE_WINDOW_TICKS) started.poll();
        // The person's own clicks come first.
        if (started.size() >= PAGES_PER_WINDOW - 2) return;
        refreshes++;
        start(host, new Request(refresh.url(), false, null), position, now);
    }

    private boolean document(WebFetch.Response response) {
        var type = response.headers().getOrDefault("content-type", "text/html").toLowerCase(java.util.Locale.ROOT);
        var text = new String(response.body(), StandardCharsets.UTF_8);
        status = response.status();
        document = fetching;
        documentKey = fetching.secure() ? fetch.ownerHash() : "";
        var kind = Pictures.kind(type, fetching.path());
        if (kind != null) {
            var picture = Pictures.parse(kind, text);
            if (picture == null) return failed("invalid");
            parsed = new HtmlParser.Parsed("Picture", List.of(), List.of(), List.of(), null);
            blocks = new ArrayList<>(List.of(new WebPage.Block(WebPage.Kind.IMAGE, List.of(), List.of(), picture, -1,
                    -1)));
            return show();
        }
        if (type.startsWith("text/html")) {
            parsed = HtmlParser.parse(text, fetching);
            if (parsed.refused()) return failed("private_data");
        } else if (type.startsWith("text/") || type.startsWith("application/json")) {
            var clean = text.length() > HtmlParser.MAX_TEXT ? text.substring(0, HtmlParser.MAX_TEXT) : text;
            clean = clean.replace("\r", "").replaceAll("[\\x00-\\x08\\x0B-\\x1F\\x7F]", "").replace("\t", "  ");
            parsed = new HtmlParser.Parsed("", List.of(WebPage.Block.text(WebPage.Kind.PREFORMATTED,
                    List.of(new WebPage.Span(clean, null)))), List.of(), List.of(), null);
        } else {
            return failed("unsupported");
        }
        blocks = new ArrayList<>(parsed.blocks());
        image = -1;
        return nextPicture();
    }

    private boolean nextPicture() {
        while (++image < parsed.images().size()) {
            var url = parsed.images().get(image).url();
            if (Pictures.kind(null, url.path()) == null) continue;
            // A secure page loads nothing in the open: the alternative text stays.
            if (document.secure() && !url.secure()) continue;
            fetch(url, false, null);
            return false;
        }
        return show();
    }

    private boolean picture(WebFetch.Response response) {
        if (response != null && response.status() == 200) {
            var reference = parsed.images().get(image);
            var picture = Pictures.parse(Pictures.kind(response.headers().get("content-type"), reference.url().path()),
                    new String(response.body(), StandardCharsets.UTF_8));
            if (picture != null && reference.block() < blocks.size()) {
                var old = blocks.get(reference.block());
                blocks.set(reference.block(),
                        new WebPage.Block(old.kind(), old.spans(), old.rows(), picture, -1, -1));
            }
        }
        return nextPicture();
    }

    private boolean show() {
        var title = parsed.title().isEmpty() ? document.host() : parsed.title();
        var wanted = status < 400 && !typing(parsed.forms()) ? parsed.refresh() : null;
        finish(new WebPage(document.toString(), status, title, null, List.copyOf(blocks), parsed.forms(),
                parsed.tools()));
        pageKey = documentKey;
        if (sending && status < 400) answered++;
        sending = false;
        refresh = wanted;
        if (wanted != null) refreshAt = lastTick + (long) wanted.seconds() * TICKS_PER_SECOND;
        return true;
    }

    /** A page with something to fill in is not swept away under the person's fingers. */
    private static boolean typing(List<WebPage.Form> forms) {
        return forms.stream().flatMap(f -> f.fields().stream())
                .anyMatch(f -> !f.type().equals("hidden") && !f.type().equals("submit"));
    }

    /** A silence on a network which wants a sign-up is that, and not the site's fault. */
    private String cause(String code) {
        if (!code.equals("timeout") || host == null) return code;
        var walled = host.interfaces().stream().filter(InterfaceInfo::restricted).findFirst().orElse(null);
        if (walled == null) return code;
        var portal = walled.portal() == null ? null : WebUrl.parse(walled.portal());
        return portal != null && portal.host().equals(current.url().host()) ? code : "restricted";
    }

    /** That the network wants a service, and why this phone has none as far as its router told it. */
    private String unserved() {
        var state = host == null ? "" : host.interfaces().stream().filter(InterfaceInfo::restricted)
                .filter(i -> i.serving() != null).map(i -> i.serving().state()).findFirst().orElse("");
        return "This network needs a service before you can open this site." + switch (state) {
            case "blocked" -> " Your provider has blocked this phone.";
            case "ended" -> " The time of your service is over.";
            case "used_up" -> " The data of your service is used up.";
            case "waiting" -> " Your provider has not approved this phone yet.";
            default -> "";
        };
    }

    private boolean failed(String failure) {
        var code = cause(failure);
        var message = switch (code) {
            case "restricted" -> unserved();
            case "not_found" -> "Site not found. Check the address.";
            case "timeout" -> "The site took too long to respond.";
            case "refused" -> "No web server is running at this address.";
            case "host_down" -> "The server is offline.";
            case "no_route", "unreachable" -> "This network can't reach the site.";
            case "no_address", "link_down" -> "No connection. Check Settings > Networks.";
            case "too_large" -> "Page too large for this phone.";
            case "too_many_redirects" -> "Too many redirects.";
            case "unsupported" -> "Unsupported file type.";
            case "untrusted" -> "Couldn't verify the site address.";
            case "expired" -> "The site's certificate has expired.";
            case "tls_failed" -> "Couldn't connect securely.";
            case "insecure_redirect" -> "Blocked a redirect to an insecure page.";
            case "private_data" -> "This page was refused: it could send your phone's data to the site.";
            default -> "The connection failed (" + code.replace('_', ' ') + ").";
        };
        var kept = keeper == null || current.post() || !UNREACHED.contains(code) ? null
                : keeper.apply(current.url().toString());
        if (kept != null && finishKept(kept)) return true;
        finish(WebPage.error(current.url().toString(), code, message));
        return true;
    }

    private void finish(WebPage next) {
        // The same page again keeps the screen the person is on.
        if (page == null || !page.url().equals(next.url())) {
            screen = "";
            screens.clear();
        }
        page = next;
        pageKey = "";
        refused = null;
        if (next.error() == null) visited.accept(next);
        // Keep the final address, so that back and reload go where the person is. A form is never kept:
        // coming back to its result only fetches the address, it does not send the data again.
        var landed = WebUrl.parse(next.url());
        var request = new Request(landed != null ? landed : current.url(), false, null);
        if (replace >= 0) {
            history.set(replace, request);
            position = replace;
        } else {
            while (history.size() > position + 1) history.removeLast();
            history.add(request);
            if (history.size() > MAX_HISTORY) {
                history.removeFirst();
                appFloor = Math.max(0, appFloor - 1);
            }
            position = history.size() - 1;
        }
        cancel();
    }
}
