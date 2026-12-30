package dev.trunkline.client.phone;

import dev.trunkline.platform.ClientPlatform;
import java.util.function.Supplier;
import java.util.function.Consumer;
import java.util.function.BooleanSupplier;
import dev.trunkline.client.ui.Btn;
import dev.trunkline.client.ui.Icon;
import dev.trunkline.client.ui.IconView;
import dev.trunkline.client.ui.Notices;
import dev.trunkline.client.ui.TextInput;
import dev.trunkline.client.ui.Theme;
import dev.trunkline.client.ui.Toggle;
import dev.trunkline.client.ui.Txt;
import dev.trunkline.core.phone.PhoneNames;
import dev.trunkline.mod.cell.CellRules;
import dev.trunkline.mod.cell.PhoneData;
import dev.trunkline.mod.cell.approve.ApprovalPin;
import dev.trunkline.mod.cell.web.PhoneLink;
import dev.trunkline.mod.cell.web.PhoneTools;
import dev.trunkline.mod.cell.web.Senses;
import dev.trunkline.mod.cell.web.WebTabs;
import dev.trunkline.mod.gui.phone.PhoneAction;
import dev.trunkline.mod.gui.phone.PhonePackets;
import dev.trunkline.mod.gui.phone.PhoneView;
import dev.trunkline.mod.gui.phone.page.AppsView;
import dev.trunkline.mod.gui.phone.page.PageAction;
import dev.trunkline.mod.gui.phone.page.PageView;
import dev.trunkline.mod.gui.phone.page.PhonePagePackets;
import io.wispforest.owo.ui.base.BaseComponent;
import io.wispforest.owo.ui.container.Containers;
import io.wispforest.owo.ui.container.FlowLayout;
import io.wispforest.owo.ui.core.HorizontalAlignment;
import io.wispforest.owo.ui.core.CursorStyle;
import io.wispforest.owo.ui.core.Insets;
import io.wispforest.owo.ui.core.OwoUIDrawContext;
import io.wispforest.owo.ui.core.Size;
import io.wispforest.owo.ui.core.Sizing;
import io.wispforest.owo.ui.core.Surface;
import io.wispforest.owo.ui.core.VerticalAlignment;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import org.lwjgl.glfw.GLFW;

/** The cellphone: status bar, apps and their pages, back and home. */
public final class CellScreen extends PhoneShell {
    private record Route(String page, String arg) {
    }

    private static final int MAX_MESSAGE = 500;

    private PhoneView view;
    private final ArrayDeque<Route> stack = new ArrayDeque<>();
    /** What has been typed on the page on screen. */
    private final Map<String, String> form = new HashMap<>();
    private final Map<String, String> initial = new HashMap<>();
    private String hiddenCall = "";
    private String followedCall = "";
    private final SetupPages setup = new SetupPages(this, form);
    private final AppPages apps = new AppPages(this);
    private final AppActions actions = new AppActions(this);

    AppPages apps() {
        return apps;
    }
    private final SensePages senses = new SensePages(this);
    /** Words to start the next new message with. */
    private String pendingText = "";
    /** Who was missed last, as the number pad says it while it is open. */
    private Component missed;
    private final ConfirmPage confirmPage = new ConfirmPage(this);
    /** A contact from a page's link, waiting for the editor. */
    private String linkName = "";
    private String linkNumber = "";
    private final SimPages sim = new SimPages(this, form);
    private final SuggestPages suggest = new SuggestPages(this, form);
    private boolean showKey;
    private String joinError = "";
    private FlowLayout navBar;
    /** When the view on screen arrived, to count the PIN's wait down. */
    private long viewAt = System.currentTimeMillis();
    private String lockKey = "";
    /** What the PIN pad says was wrong, or null; when it was last shaken; the step of the PIN page. */
    private Component padError;
    private long shakenAt;
    private String pinStep = "new";
    private FlowLayout footerFlow;

    // ---- toasts ----

    @Override
    String shown(String peer) {
        return CellRules.stranger(peer, view.domain());
    }

    boolean reading(String peer) {
        var top = (Route) page();
        return top.page().equals("messages") || top.page().equals("text") && top.arg().endsWith(" " + peer);
    }

    private record Card(Notices.Notice notice, int x, int y, int width, int height) {
    }

    private final List<Card> cards = new ArrayList<>();

    @Override
    public void render(net.minecraft.client.gui.GuiGraphics g, int mouseX, int mouseY, float delta) {
        super.render(g, mouseX, mouseY, delta);
        cards.clear();
        var screen = screenColumn();
        if (screen == null) return;
        // Nothing is drawn over the confirm sheet.
        if (pageName().equals("confirm")) {
            confirmPage.frame();
            return;
        }
        var pose = g.pose();
        pose.pushPose();
        pose.scale(zoom(), zoom(), 1);
        pose.translate(0, 0, 400);
        for (var notice : Notices.current()) {
            if (!notice.owner().equals(view.phone())) continue;
            // One at a time, over the status and title bars: no text box and no button is under it.
            int x = screen.x() + 3, width = screen.width() - 6;
            int y = Math.max(screen.y() + 1, headerBottom() - 30);
            cards.add(new Card(notice, x, y, width, Notices.draw(g, notice, x, y, width, 1)));
            break;
        }
        pose.popPose();
    }

    @Override
    public boolean mouseClicked(double x, double y, int button) {
        double across = x / zoom(), down = y / zoom();
        for (var card : cards) {
            if (across < card.x() || across >= card.x() + card.width() || down < card.y()
                    || down >= card.y() + card.height()) {
                continue;
            }
            var target = card.notice().target();
            var kind = card.notice().kind();
            Notices.dismiss(view.phone(), kind, target);
            // Each kind of toast opens its own app.
            Runnable open = () -> {
                closeSheet();
                switch (kind) {
                    case "text" -> {
                        if (!apps.openDefault(false)) go("messages", "");
                    }
                    case "missed", "declined" -> {
                        if (!apps.openDefault(true)) fillKeypad(target);
                    }
                    case "network" -> go("networks");
                    case "notice" -> go("apps");
                    default -> {
                    }
                }
            };
            if (dirty()) confirm(say("discard.text"), say("discard.yes"), open);
            else open.run();
            return true;
        }
        var before = uiAdapter() == null ? null : uiAdapter().rootComponent.focusHandler().focused();
        boolean handled = super.mouseClicked(x, y, button);
        // The click which enters the address line selects what is there; the box has set the cursor by now.
        var after = uiAdapter() == null ? null : uiAdapter().rootComponent.focusHandler().focused();
        if (after instanceof io.wispforest.owo.ui.component.TextBoxComponent box
                && PageText.selectsAll(box.id(), before != after, button)) {
            box.moveCursorToEnd(false);
            box.setHighlightPos(0);
        }
        return handled;
    }

    // ---- what is kept while the phone is put away ----

    /** Pages which must start afresh instead: add here any page where coming back half way would be unsafe. */
    private static final Set<String> NEVER_RESTORED = Set.of("confirm");

    private record Saved(List<Route> pages, Map<String, String> form, Map<String, String> initial,
            Map<Integer, TypedPage> typed, double scroll, String urlDraft, String draftFor) {
    }

    private final Map<Integer, TypedPage> typed = new HashMap<>();
    /** The browser has just come on screen, or another tab has: its own scroll position is due. */
    private boolean restoreScroll;

    private TypedPage tab() {
        return typed.computeIfAbsent(view.web().tab(), id -> new TypedPage());
    }

    private void noteScroll() {
        if (uiAdapter == null || !pageName().equals("web") || view.web().tab() == 0 || restoreScroll
                || pendingScroll >= 0) return;
        tab().scroll = scrolled();
        tab().address = view.web().address();
    }

    /** By phone id, in memory only, until the player leaves the world or server. */
    private static final Map<String, Saved> KEPT = new PhoneCache<>();

    /** Password boxes seen; what was typed into them is never kept. */
    private final Set<String> secrets = new HashSet<>();
    /** Where to scroll once the page's contents have arrived, or -1. */
    private double pendingScroll = -1;
    /** An address typed but not opened, and the page which was showing then. */
    private String urlDraft;
    private String draftFor = "";

    static void forget() {
        SetupPages.forget();
        PageViews.forget();
        KEPT.clear();
    }

    private void keep() {
        noteScroll();
        typed.values().forEach(t -> t.fields.keySet().removeAll(secrets));
        var pages = new ArrayList<Route>();
        stack.descendingIterator().forEachRemaining(pages::add);
        var kept = new HashMap<>(form);
        var first = new HashMap<>(initial);
        kept.keySet().removeAll(secrets);
        first.keySet().removeAll(secrets);
        var top = stack.peek();
        boolean covered = callShowing();
        var draft = urlDraft;
        var from = draftFor;
        if (top.page().equals("web")) {
            var typed = kept.getOrDefault("url", "");
            var address = view.web().address();
            if (!address.isEmpty()) {
                draft = typed.isEmpty() || typed.equals(address) ? null : typed;
                from = address;
            }
        }
        double at = pendingScroll >= 0 ? pendingScroll : covered ? -1 : scrolled();
        KEPT.put(view.phone(), new Saved(pages, kept, first, new HashMap<>(typed), at, draft, from));
    }

    private void restore() {
        var saved = KEPT.get(view.phone());
        if (saved == null) return;
        int restored = 0;
        for (var route : saved.pages()) {
            if (missing(route) || NEVER_RESTORED.contains(route.page())) break;
            if (restored++ > 0) stack.push(route);
        }
        // What was typed and how far down belong to the last page; without it they are dropped.
        if (restored < saved.pages().size()) return;
        form.putAll(saved.form());
        initial.putAll(saved.initial());
        typed.putAll(saved.typed());
        pendingScroll = saved.scroll();
        urlDraft = saved.urlDraft();
        draftFor = saved.draftFor();
    }

    /** Whether the thing a page was about has been deleted since. */
    private boolean missing(Route route) {
        var id = route.arg().split(" ", 2)[0];
        return switch (route.page()) {
            case "edit" -> !id.equals("0") && contact(id) == null;
            case "bookmark" -> !id.equals("0")
                    && view.bookmarks().stream().noneMatch(b -> String.valueOf(b.id()).equals(id));
            case "app" -> apps.gone(id);
            default -> false;
        };
    }

    private void resumeScroll() {
        if (pendingScroll >= 0 && !callShowing() && scrollBack(pendingScroll)) pendingScroll = -1;
    }

    private void moved() {
        noteScroll();
        pendingScroll = -1;
        urlDraft = null;
    }

    @Override
    protected void init() {
        super.init();
        resumeScroll();
    }

    @Override
    public boolean mouseScrolled(double x, double y, double across, double down) {
        pendingScroll = -1;
        restoreScroll = false;
        return super.mouseScrolled(x, y, across, down);
    }

    CellScreen(PhoneView view) {
        super(Component.empty());
        this.view = view;
        stack.push(new Route("home", ""));
        restore();
        // A SIM has just set this phone up: the server sent what it did ahead of the screen.
        var card = PageViews.of(view.phone()).sim;
        if (card != null && card.hello()) {
            while (stack.size() > 1) stack.pop();
            stack.push(new Route("sim", ""));
        }
        lockKey = lockKey();
        follow();
        seen(view.call());
        if (callPages.news(view.calls())) hiddenCall = "";
    }

    public PhoneView view() {
        return view;
    }

    /** The name of the page on screen, for the client tests. */
    public String pageName() {
        return ((Route) page()).page();
    }

    private void follow() {
        if (ongoing(view.call())) followedCall = view.call().callId();
    }

    void update(PhoneView next) {
        noteScroll();
        var before = view;
        view = next;
        viewAt = System.currentTimeMillis();
        seen(next.call());
        follow();
        // A second caller or a question to connect comes to the front, over whatever was open.
        if (callPages.news(next.calls())) {
            hiddenCall = "";
            closeSheet();
        }
        int tab = next.web().tab();
        if (tab > 0 && tab != before.web().tab()) restoreScroll = true;
        if (!next.web().tabs().isEmpty()) {
            typed.keySet().retainAll(next.web().tabs().stream().map(PhoneView.TabRow::id).toList());
        }
        tab().arrived(next.web());
        navigate();
        if (pageName().equals("web")) senses.arrived(next.web(), tab().fields);
        if (pageName().equals("web") && !lockKey.equals(lockKey())) {
            lockKey = lockKey();
            rebuildSubheader();
        }
        if (pageName().equals("networks") && before.manual() != next.manual()) rebuildFooter();
        webBar();
        confirmed(before);
        // The full screen of an app comes and goes with the site shown.
        if (pageName().equals("web") && !before.web().app().equals(next.web().app())) {
            rebuildHeader();
            rebuildSubheader();
        }
        // Another page in the same tab starts at its top.
        if (pageName().equals("web") && !restoreScroll && tab == before.web().tab()
                && !next.web().address().equals(before.web().address())) {
            pendingScroll = 0;
        }
        if (restoreScroll && pageName().equals("web") && tab > 0 && !next.web().loading()) {
            pendingScroll = next.web().address().equals(tab().address) ? tab().scroll : 0;
            restoreScroll = false;
        }
        resumeScroll();
    }

    /** A section which is sent on its own has arrived. */
    void pageArrived(PageView page) {
        navigate();
        if (page instanceof AppsView) apps.arrived();
    }

    /** The confirm sheet follows its request: who asks is told late, and once answered the page behind is back. */
    private void confirmed(PhoneView before) {
        if (!pageName().equals("confirm")) return;
        var now = view.confirm();
        if (!before.confirm().domain().equals(now.domain())) rebuildSubheader();
        if (now.id().equals(route().arg()) && now.state().equals("done")) {
            toast(say(now.answer().equals("yes") ? "confirm.done" : "confirm.cancelled"), true, null);
            pop();
            setup.hurry();
        }
    }

    // ---- frame ----

    /** The smallest comfortable phone; a bigger window gets bigger pixels, then more room. */
    private static final Size NOMINAL = Size.of(184, 290);
    /** How much of the window's height the phone takes. */
    private static final float TALL = 0.88f;

    @Override
    Size nominalSize() {
        return NOMINAL;
    }

    @Override
    Size deviceSize() {
        int tall = Math.min(height - 4, Math.round(height * TALL));
        return Size.of(Math.min(width - 6, Math.max(NOMINAL.width(), Math.round(tall * 0.6f))), tall);
    }

    /**
     * Each unit of the phone is a whole number of screen pixels, so that text stays sharp; that number follows
     * the window's size, not the GUI scale.
     */
    @Override
    float fit(com.mojang.blaze3d.platform.Window window) {
        double scale = window.getGuiScale();
        double room = window.getHeight() * TALL;
        int pixels = Math.max(1, (int) (room / NOMINAL.height()));
        if (pixels < 2 && scale >= 2 && room / 2 >= 200) pixels = 2;
        while (pixels > 1 && window.getWidth() / pixels < NOMINAL.width() + 6) pixels--;
        return (float) (pixels / scale);
    }

    @Override
    FlowLayout frame(FlowLayout root, int w, int h) {
        var device = Containers.verticalFlow(Sizing.fixed(w), Sizing.fixed(h));
        device.surface((context, c) -> {
            Theme.rounded(context, c.x() - 1, c.y() - 1, c.width() + 2, c.height() + 2, 0xFF5B667C);
            Theme.rounded(context, c.x(), c.y(), c.width(), c.height(), 0xFF0B0D11);
            Theme.rounded(context, c.x() + c.width() / 2 - 14, c.y() + 3, 28, 3, 0xFF2A303C);
        });
        device.padding(Insets.of(9, 4, 5, 5));
        var screen = Containers.verticalFlow(Sizing.fill(100), Sizing.fill(100));
        screen.surface((context, c) -> {
            Look.wallpaper(context, view.wallpaper(), c.x(), c.y(), c.width(), c.height());
        });
        screen.child(new StatusBar());
        device.child(screen);
        root.child(device);
        return screen;
    }

    @Override
    void footerRow(FlowLayout screen) {
        var bar = line();
        bar.surface(Surface.flat(0x99000000));
        bar.padding(Insets.of(1));
        bar.horizontalAlignment(HorizontalAlignment.CENTER);
        bar.gap(36);
        navBar = bar;
        screen.child(bar);
    }

    /** The one way back. The home screen has nowhere to go back to, so its tip is there instead. */
    @Override
    void navigated() {
        boolean atHome = pageName().equals("home");
        navBar.configure((FlowLayout bar) -> {
            bar.clearChildren();
            if (atHome) {
                bar.child(mini("help", Parts.Art.of(Icon.HELP), say("help.tip"), this::homeHelp));
            } else {
                bar.child(mini("nav-back", Parts.Art.of(Icon.BACK), say("back.tip"), this::pressBack));
            }
            bar.child(mini("nav-home", Parts.Art.of(Icon.HOME), say("home.tip"), this::home));
        });
    }

    /** Signal, network, in-game time and unread messages, read from the view as it is drawn. */
    private final class StatusBar extends BaseComponent {
        StatusBar() {
            sizing(Sizing.fill(100), Sizing.fixed(11));
        }

        @Override
        public void draw(OwoUIDrawContext context, int mouseX, int mouseY, float partialTicks, float delta) {
            // The confirm sheet covers the whole phone, this strip too.
            if (pageName().equals("confirm")) {
                context.fill(x, y, x + width, y + height, ConfirmPage.COLOUR);
                return;
            }
            context.fill(x, y, x + width, y + height, 0x99000000);
            signalBars(context, x + 3, y + 2, view.signal());
            int name = x + 19;
            if (view.signal() > 0) {
                if (view.kind().equals("tower")) PixelIcons.TOWER.draw(context, name - 2, y, Theme.MUTED);
                else Icon.WIFI.draw(context, name - 2, y, Theme.MUTED);
                name += 13;
            }
            var font = Parts.font();
            var time = lit(timeNow());
            int timeWidth = font.width(time);
            context.drawString(font, time, x + width - timeWidth - 3, y + 2, Theme.TEXT, false);
            int right = x + width - timeWidth - 7;
            if (view.unread() > 0) {
                var count = String.valueOf(view.unread());
                right -= font.width(count) + 16;
                PixelIcons.MESSAGE.draw(context, right, y, Theme.TEXT);
                context.drawString(font, count, right + 14, y + 2, Theme.BAD, false);
            }
            // What keeps the phone quiet, so that a call which never rang has its explanation on screen.
            if (view.silent()) {
                right -= 14;
                PixelIcons.BELL_OFF.draw(context, right, y, Theme.MUTED);
            }
            if (view.prefs().dnd()) {
                right -= 14;
                PixelIcons.MOON.draw(context, right, y, Theme.WARN);
            }
            if (view.prefs().missed() > 0) {
                right -= 14;
                PixelIcons.MISSED.draw(context, right, y, Theme.BAD);
            }
            var network = view.signal() == 0 ? say("status.no_signal") : lit(view.network());
            Parts.text(context, network, name, y + 2, right - name - 3, Theme.MUTED);
        }
    }

    static void signalBars(OwoUIDrawContext context, int x, int y, int signal) {
        for (int bar = 0; bar < 4; bar++) {
            context.fill(x + bar * 3, y + 6 - (bar + 1) * 2 + 1, x + bar * 3 + 2, y + 7,
                    bar < signal ? Theme.TEXT : 0xFF4A5368);
        }
    }

    // ---- where we are ----

    private boolean callShowing() {
        var call = view.call();
        return call.present() && !call.callId().equals(hiddenCall)
                && (ongoing(call) || call.callId().equals(followedCall));
    }

    @Override
    Object page() {
        return callShowing() ? new Route("call", view.call().callId()) : stack.peek();
    }

    private Route route() {
        return (Route) page();
    }

    /** Lower down it would lie over the apps of the home screen, or over a PIN box. */
    @Override
    boolean toastOnTop() {
        return List.of("home", "pin", "call").contains(pageName());
    }

    @Override
    void entered() {
        var route = route();
        // A PIN is typed afresh every time: nothing keeps it from one page to another.
        form.keySet().removeIf(k -> k.startsWith("pin"));
        padError = null;
        pinStep = view.confirm().pin() ? "old" : "new";
        if (route.page().equals("confirm")) confirmPage.entered(route.arg());
        if (route.page().equals("apps")) Notices.dismiss(view.phone(), "notice");
        if (route.page().equals("web")) restoreScroll = true;
        if (route.page().equals("text")) Notices.dismiss(view.phone(), "text", peerOf(route.arg()));
        if (route.page().equals("phone")) sawMissed();
        var app = switch (route.page()) {
            case "messages", "text", "compose" -> "messages";
            case "web", "tabs", "bookmarks", "bookmark", "setup" -> "web";
            case "settings", "networks", "join", "number", "manual", "sound", "wallpaper", "about", "getnumber", "calls",
                    "search" ->
                "settings";
            case "phone" -> "phone";
            case "contacts", "edit" -> "contacts";
            case "confirm" -> "confirm";
            case "pin" -> "settings";
            case "sim" -> "sim";
            case "apps", "app" -> "apps";
            case "suggest" -> "suggest";
            default -> "home";
        };
        var about = route.page().equals("text") ? peerOf(route.arg())
                : route.page().equals("confirm") ? route.arg() : "";
        send(new PhoneAction.Watch(app, about));
    }

    void go(String page, String arg) {
        missed = null;
        moved();
        form.clear();
        initial.clear();
        showKey = false;
        joinError = "";
        if (callShowing()) hiddenCall = view.call().callId();
        stack.push(new Route(page, arg));
        navigate();
    }

    private void go(String page) {
        go(page, "");
    }

    /** Back without asking: what was on the page has been saved or given up. */
    void pop() {
        missed = null;
        moved();
        joinError = "";
        form.clear();
        initial.clear();
        if (stack.size() > 1) stack.pop();
        navigate();
    }

    boolean dirty() {
        return initial.entrySet().stream()
                .anyMatch(e -> !form.getOrDefault(e.getKey(), "").equals(e.getValue()))
                || !form.getOrDefault("text", "").isBlank();
    }

    @Override
    boolean goBack() {
        if (callShowing()) {
            hiddenCall = view.call().callId();
            navigate();
            return true;
        }
        // In an app's full screen there is no browser arrow: this one goes back a page first.
        if (pageName().equals("web") && !view.web().app().isEmpty() && view.web().canBack()) {
            send(new PhoneAction.Back());
            return true;
        }
        if (stack.size() <= 1) return false;
        if (dirty()) confirm(say("discard.text"), say("discard.yes"), this::pop);
        else pop();
        return true;
    }

    void home() {
        missed = null;
        if (callShowing() && dirty()) {
            // Leaving the call view shows what was being typed under it again instead of dropping it.
            hiddenCall = view.call().callId();
            navigate();
            return;
        }
        Runnable leave = () -> {
            moved();
            form.clear();
            initial.clear();
            if (callShowing()) hiddenCall = view.call().callId();
            while (stack.size() > 1) stack.pop();
            navigate();
        };
        if (!callShowing() && dirty()) confirm(say("discard.text"), say("discard.yes"), leave);
        else leave.run();
    }

    @Override
    Object bodyKey() {
        var route = route();
        return switch (route.page()) {
            case "home" -> List.of(view.number(), view.signal() == 0, view.carrier(), view.unread(), view.signup(),
                    view.call().timeless(), view.portal(), view.prefs().missed(), section(pages().apps));
            case "confirm" -> confirmPage.key();
            case "pin" -> List.of(view.confirm().pin(), view.confirm().pinWait() > 0, pinStep);
            case "trusted" -> view.trusted();
            case "guide" -> List.of(route, view.signal() == 0, view.number());
            case "getnumber" -> List.of(view.number(), view.signup(), view.signal(), view.carrier(), view.network());
            case "phone" -> List.of(ongoing(view.call()), view.recents(), view.number().isEmpty(), view.signal() == 0,
                    missed == null ? "" : missed);
            case "messages", "text" -> List.of(route, view.texts(), view.signal() == 0);
            case "compose" -> List.of(view.contacts());
            case "contacts" -> view.contacts();
            case "web" -> List.of(view.web(), view.signal() == 0, view.sites(), view.bookmarks(), setup.view().engine(),
                    section(pages().suggest));
            case "apps", "app" -> section(pages().apps);
            case "sim" -> List.of(section(pages().sim), view.number(), view.carrier(), section(pages().apps));
            case "suggest" -> section(pages().suggest);
            case "setup" -> setup.view();
            case "search" -> List.of(setup.view().chosen(), setup.view().suggested());
            case "tabs" -> List.of(view.web().tabs(), view.web().tab());
            case "bookmarks" -> view.bookmarks();
            case "settings" -> List.of(view.number(), view.network(), view.signal(), view.ringtone(), view.silent(),
                    view.wallpaper(), view.trusted().size(), view.confirm().pin(), view.prefs(),
                    setup.view().engine(), section(pages().sim), section(pages().suggest), section(pages().apps));
            case "networks" -> List.of(view.networks(), view.known(), view.openNetworks(), view.manual());
            case "number" -> List.of(view.number(), view.domain(), view.exchange(), view.registered(),
                    view.address(), view.signup());
            case "about" -> List.of(view.number(), view.exchange(), view.registered(), view.network(),
                    view.address(), view.signal(), view.contacts().size(), view.prefs().stored(),
                    view.recents().size(), view.bookmarks().size());
            case "sound" -> List.of(view.ringtone(), view.silent());
            case "wallpaper" -> view.wallpaper();
            case "call" -> List.of(view.call().timeless(), view.calls());
            case "calls" -> List.of(view.prefs(), view.contacts());
            default -> route;
        };
    }

    private PageViews.Sections pages() {
        return PageViews.of(view.phone());
    }

    /** A section as part of what a page shows: "" while nothing has arrived, which an empty section is not. */
    private static Object section(Object arrived) {
        return arrived == null ? "" : arrived;
    }

    // ---- title bars, footers ----

    private PhoneView.ContactRow contact(String id) {
        return view.contacts().stream().filter(c -> String.valueOf(c.id()).equals(id)).findFirst().orElse(null);
    }

    private String nameOf(String number) {
        return view.contacts().stream().filter(c -> c.number().equals(number)
                || c.number().equals(number + "@" + view.domain())).map(PhoneView.ContactRow::name).findFirst()
                .orElse("");
    }

    private Component display(String number) {
        var name = nameOf(number);
        return lit(name.isEmpty() ? shown(number) : name);
    }

    /** The number of the text a "text" page is about; its argument is "key number". */
    private static String peerOf(String arg) {
        return arg.substring(arg.indexOf(' ') + 1);
    }

    private PhoneView.TextRow textRow(String arg) {
        var key = arg.split(" ", 2)[0];
        return view.texts().stream().filter(t -> String.valueOf(t.key()).equals(key)).findFirst().orElse(null);
    }

    @Override
    void buildHeader(FlowLayout header) {
        var route = route();
        boolean confirm = route.page().equals("confirm");
        header.surface(Surface.flat(confirm ? ConfirmPage.COLOUR : 0x66000000));
        header.verticalSizing(Sizing.fixed(route.page().equals("home") ? 0 : 18));
        switch (route.page()) {
            case "home" -> {
            }
            case "guide" -> title(header, say(route.arg().isEmpty() ? "title.guide" : "guide." + route.arg()), false);
            case "messages" -> title(header, say("title.messages"), false);
            case "text" -> {
                // Never a contact's name over a sender the exchange did not prove.
                var message = textRow(route.arg());
                var peer = peerOf(route.arg());
                title(header, message != null && message.verified() || message != null && message.failed()
                        ? display(peer) : lit(shown(peer)), false);
            }
            case "contacts" -> title(header, say("app.contacts"), false,
                    mini("add", Parts.Art.of(Icon.PLUS), say("contacts.add"), () -> go("edit", "0")));
            case "edit" -> title(header, say(route.arg().startsWith("0") ? "contacts.new" : "contacts.edit"), false);
            case "bookmarks" -> title(header, say("web.bookmarks"), false);
            case "bookmark" -> title(header, say("web.bookmark.edit"), false);
            case "confirm" -> confirmPage.header(header);
            case "web" -> {
                if (view.web().app().isEmpty()) webToolbar(header);
                else appStrip(header);
            }
            case "call" -> title(header, say("app.phone"), false);
            case "app" -> title(header, apps.title(route.arg()), false);
            default -> title(header, say("title." + route.page()), false);
        }
    }

    /** An app's full screen: its name alone, and a tap on it shows who it really is. Pages draw nothing here. */
    private void appStrip(FlowLayout header) {
        header.verticalSizing(Sizing.fixed(12));
        var reload = mini("web-reload", Parts.Art.of(Icon.RESET), say("web.reload"),
                () -> send(new PhoneAction.Reload()));
        reload.sizing(Sizing.fixed(16), Sizing.fixed(12));
        var strip = button("app-strip", lit(view.web().app()), null, Btn.Style.GHOST, () -> {
            // While the first page is still on its way there is nothing proven to show.
            if (view.web().secure()) padlockSheet();
        });
        strip.sizing(Sizing.fill(100), Sizing.fixed(12));
        var holder = Containers.verticalFlow(Sizing.expand(), Sizing.content());
        holder.child(strip);
        header.child(holder);
        header.child(reload);
    }

    /** The browser's own controls, at the top as in a browser: chevrons, unlike the phone's back arrow below. */
    private void webToolbar(FlowLayout header) {
        header.child(mini("web-back", Parts.Art.of(PixelIcons.PREVIOUS), say("web.back"),
                () -> send(new PhoneAction.Back())));
        header.child(mini("web-forward", Parts.Art.of(PixelIcons.FORWARD), say("web.forward"),
                () -> send(new PhoneAction.Forward())));
        header.child(mini("web-reload", Parts.Art.of(Icon.RESET), say("web.reload"),
                () -> send(new PhoneAction.Reload())));
        var state = Containers.verticalFlow(Sizing.expand(), Sizing.content());
        state.child(new Parts.Live(() -> view.web().loading() ? say("web.loading") : Component.empty(),
                () -> Theme.WARN, 1));
        header.child(state);
        header.child(mini("web-start", Parts.Art.of(PixelIcons.APPS), say("web.start_page"),
                () -> send(new PhoneAction.StartPage())));
        header.child(mini("web-tabs", tabCount(), say("web.tabs"), () -> go("tabs")));
        header.child(mini("web-more", Parts.Art.of(PixelIcons.MORE), say("web.more"), this::moreSheet));
    }

    /** A framed number: how many tabs are open. */
    private Parts.Art tabCount() {
        return (g, x, y, colour) -> {
            g.fill(x, y, x + 12, y + 1, colour);
            g.fill(x, y + 11, x + 12, y + 12, colour);
            g.fill(x, y, x + 1, y + 12, colour);
            g.fill(x + 11, y, x + 12, y + 12, colour);
            var count = String.valueOf(Math.max(1, view.web().tabs().size()));
            g.drawString(Parts.font(), count, x + 6 - Parts.font().width(count) / 2, y + 2, colour, false);
        };
    }

    /** What the page menu offers for the page itself: the browser's three dots, and an app's name strip. */
    private void pageMenu(FlowLayout box) {
        var keep = button("web-keep", say("web.keep"), Icon.PLUS, Btn.Style.NORMAL, () -> {
            closeSheet();
            var web = view.web();
            var title = web.title().length() > 48 ? web.title().substring(0, 48) : web.title();
            send(new PhoneAction.SaveBookmark(0, title, web.address()));
        });
        if (!view.web().address().isEmpty()) {
            box.child(keep);
        }
        box.child(button("bookmarks", say("web.bookmarks"), null, Btn.Style.NORMAL, () -> {
            closeSheet();
            go("bookmarks");
        }));
    }

    private void moreSheet() {
        sheet(box -> {
            pageMenu(box);
            box.child(button("help", say("help.tip"), Icon.HELP, Btn.Style.NORMAL, () -> {
                closeSheet();
                note(help());
            }));
            box.child(button("sheet-ok", Theme.t("cancel"), null, Btn.Style.PRIMARY, this::closeSheet));
        });
    }

    private void tabsPage(FlowLayout body) {
        for (var tab : view.web().tabs()) {
            boolean start = tab.address().isEmpty();
            var title = start ? say("web.start_page") : lit(tab.title().isEmpty() ? tab.address() : tab.title());
            var row = new Parts.Row(title, () -> {
                send(new PhoneAction.SelectTab(tab.id()));
                pop();
            });
            row.art(tab.secure() ? Parts.Art.of(PixelIcons.LOCK) : Parts.Art.of(Icon.GLOBE),
                    tab.id() == view.web().tab() ? ACCENT : 0xFF44506A);
            row.subtitle(start ? say("tabs.no_address") : lit(tab.address()));
            row.id("tab-" + tab.id());
            body.child(withButton(row, mini("close-tab-" + tab.id(), Parts.Art.of(Icon.CLOSE), say("tabs.close"),
                    () -> send(new PhoneAction.CloseTab(tab.id())))));
        }
        pin(button("new-tab", say("tabs.new"), Icon.PLUS, Btn.Style.PRIMARY, () -> {
            if (view.web().tabs().size() >= WebTabs.MAX_TABS) {
                toast(say("tabs.limit"), false, null);
                return;
            }
            send(new PhoneAction.NewTab());
            pop();
        }));
    }

    /** A list row with one small button beside it. */
    private static FlowLayout withButton(io.wispforest.owo.ui.core.Component row,
            io.wispforest.owo.ui.core.Component button) {
        var out = line();
        var holder = Containers.verticalFlow(Sizing.expand(), Sizing.content());
        holder.child(row);
        out.child(holder);
        out.child(button);
        return out;
    }

    @Override
    Component help() {
        return say("help." + route().page());
    }

    @Override
    void buildFooter(FlowLayout footer) {
        footerFlow = footer;
        var route = route();
        switch (route.page()) {
            case "networks" -> {
                if (view.manual()) {
                    footer.child(button("automatic", say("networks.automatic"), null, Btn.Style.PRIMARY,
                            () -> send(new PhoneAction.Leave())));
                }
            }
            default -> {
            }
        }
    }

    private void rebuildFooter() {
        footerFlow.configure((FlowLayout f) -> {
            f.clearChildren();
            buildFooter(f);
        });
    }

    // ---- pages ----

    @Override
    void buildBody(FlowLayout body) {
        var route = route();
        switch (route.page()) {
            case "home" -> homePage(body);
            case "guide" -> guidePage(body, route.arg());
            case "getnumber" -> getNumberPage(body);
            case "phone" -> phonePage(body);
            case "messages" -> messagesPage(body);
            case "text" -> textPage(body, route.arg());
            case "compose" -> composePage(body, route.arg());
            case "contacts" -> contactsPage(body);
            case "edit" -> editPage(body, route.arg());
            case "web" -> webPage(body);
            case "tabs" -> tabsPage(body);
            case "bookmarks" -> bookmarksPage(body);
            case "bookmark" -> bookmarkPage(body, route.arg());
            case "settings" -> settingsPage(body);
            case "setup" -> setup.setupPage(body);
            case "search" -> setup.searchPage(body);
            case "networks" -> networksPage(body);
            case "calls" -> callsPage(body);
            case "join" -> joinPage(body, route.arg());
            case "number" -> numberPage(body);
            case "manual" -> manualPage(body);
            case "sound" -> soundPage(body);
            case "wallpaper" -> wallpaperPage(body);
            case "about" -> aboutPage(body);
            case "call" -> callBody(body, view.call(), view.call().name(), view.calls());
            case "confirm" -> confirmPage.body(body);
            case "pin" -> pinPage(body);
            case "trusted" -> trustedPage(body);
            case "sim" -> sim.page(body);
            case "apps" -> apps.listPage(body);
            case "app" -> apps.appPage(body, route.arg());
            case "suggest" -> suggest.page(body);
            default -> {
            }
        }
    }

    private void homePage(FlowLayout body) {
        boolean setup = view.number().isEmpty();
        boolean call = ongoing(view.call());
        // A taller phone spreads the home screen out instead of leaving it all at the top.
        int tall = deviceSize().height();
        // With a button pinned under the page, everything moves up so that no app hides behind it.
        boolean lost = !setup && view.signal() == 0;
        boolean tight = setup || call || lost || !view.portal().isEmpty();
        var time = new Parts.Live(() -> lit(timeNow()), () -> Theme.TEXT, tight ? 2 : tall >= 280 ? 4 : 3);
        time.margins(Insets.top(tight ? 2 : Math.clamp((tall - 200) / 8, 3, 14)));
        // Setting up, the card and the button need the room: the status bar has the time.
        if (!setup) {
            body.child(time);
            body.child(new Parts.Live(() -> lit(dateNow()), () -> Theme.MUTED, 1));
        }
        if (call) {
            pin(big("return-call", Parts.Art.of(Icon.PHONE), say("home.return_call"), GREEN, () -> {
                hiddenCall = "";
                navigate();
            }));
        } else if (setup) {
            var card = card();
            if (view.signal() == 0) {
                card.child(words(say("setup.no_signal"), Theme.TEXT));
                pin(button("open-networks", say("setup.networks"), Icon.WIFI, Btn.Style.PRIMARY,
                        () -> go("networks")));
            } else {
                card.child(words(say("setup.welcome"), Theme.TEXT));
                pin(big("get-number", null, say("setup.get"), GREEN, () -> go("getnumber")));
            }
            body.child(card);
        }
        if (!call && !view.portal().isEmpty()) signUpCard(body);
        if (!call && lost) offline(body, say("home.offline"));
        if (!call && (setup || view.signal() == 0)) body.child(guideButton(() -> go("guide")));
        var tiles = new ArrayList<io.wispforest.owo.ui.core.Component>(List.of(
                app("phone", Parts.Art.of(PixelIcons.HANDSET), GREEN, () -> view.prefs().missed()),
                app("messages", Parts.Art.of(PixelIcons.MESSAGE), 0xFF3C8CE0, () -> view.unread()),
                app("web", Parts.Art.of(PixelIcons.GLOBE), 0xFF6B63C9, () -> 0),
                app("apps", Parts.Art.of(PixelIcons.APPS), 0xFF4C6EB8, () -> apps.view().unread()),
                app("settings", Parts.Art.of(PixelIcons.COG), 0xFF6B7486, () -> 0)));
        for (var installed : apps.view().apps()) tiles.add(apps.tile(installed));
        var grid = Containers.verticalFlow(Sizing.fill(100), Sizing.content());
        grid.gap(tight ? 2 : Math.clamp((tall - 270) / 5, 2, 16));
        grid.margins(Insets.top(tight ? 1 : Math.clamp((tall - 260) / 4, 1, 24)));
        for (int i = 0; i < tiles.size(); i += 3) {
            var row = line();
            row.gap(0);
            for (int k = i; k < i + 3; k++) {
                var holder = Containers.verticalFlow(Sizing.expand(33), Sizing.fixed(40));
                if (k < tiles.size()) holder.child(tiles.get(k));
                row.child(holder);
            }
            grid.child(row);
        }
        body.child(grid);
        if (!call && apps.view().apps().isEmpty()) {
            body.child(words(say("home.install_hint"), Theme.MUTED).centred());
        }
    }

    /** Says that this network wants a sign-up, with the way to it if the router names a page. */
    private void signUpCard(FlowLayout body) {
        var card = card();
        card.child(words(say("signup.needed"), Theme.WARN));
        offerSignUp();
        body.child(card);
    }

    private void offerSignUp() {
        var page = view.portal();
        if (page.isEmpty() || page.equals("-")) return;
        pin(button("sign-up", say("signup.see"), Icon.GLOBE, Btn.Style.PRIMARY, () -> {
            go("web");
            send(new PhoneAction.Navigate(page));
        }));
    }

    private Parts.AppIcon app(String name, Parts.Art art, int colour, java.util.function.IntSupplier badge) {
        var out = new Parts.AppIcon(art, colour, say("app." + name), badge, () -> {
            // The app chosen for calls or for texts; the phone's own pages stay in Settings.
            if (name.equals("phone") && apps.openDefault(true)) return;
            if (name.equals("messages") && apps.openDefault(false)) return;
            if (name.equals("web")) send(new PhoneAction.Browser());
            go(name);
        });
        out.id("app-" + name);
        out.tooltip(say("app." + name + ".tip"));
        return out;
    }

    private void getNumberPage(FlowLayout body) {
        if (!view.number().isEmpty()) {
            body.child(new IconView(Icon.CHECK, Theme.GOOD));
            body.child(words(say("setup.done"), Theme.TEXT).centred());
            body.child(new Parts.Live(() -> lit(view.number()), () -> Theme.GOOD, 3));
            body.child(words(say("setup.done.tip"), Theme.MUTED).centred());
            pin(big("done", null, say("done"), GREEN, this::home));
            return;
        }
        if (view.signal() == 0) {
            body.child(words(say("setup.no_signal"), Theme.TEXT));
            pin(button("open-networks", say("setup.networks"), Icon.WIFI, Btn.Style.PRIMARY,
                    () -> go("networks")));
            return;
        }
        var explain = view.carrier().isEmpty() ? "setup.no_carrier"
                : view.carrier().matches("[0-9.]+") ? "setup.explain_unnamed" : "setup.explain";
        body.child(words(say(explain, lit(view.network()), lit(view.carrier())), Theme.TEXT));
        // Without a carrier's exchange to ask, say what an exchange is and where to read about one.
        if (view.carrier().isEmpty()) body.child(words(say("number.exchange_help"), Theme.MUTED));
        field(body, "name", say("setup.name"), say("setup.name.tip"), form, 32, say("setup.name.hint"), null);
        if (view.carrier().isEmpty()) {
            field(body, "exchange", say("setup.exchange"), say("setup.exchange.tip"), form, 128,
                    say("setup.exchange.hint"), null);
        }
        boolean pending = view.signup().equals("pending");
        var get = big("signup", null, say(pending ? "setup.asking" : "setup.get"), GREEN, () -> send(
                new PhoneAction.SignUp(form.getOrDefault("exchange", ""), form.getOrDefault("name", ""))));
        get.enabled(!pending);
        // Why it did not work stands right above the button, where no scrolling can hide it.
        if (!pending && !view.signup().isEmpty()) {
            alert(message("gui.trunkline.cell.signup." + view.signup()));
        }
        pin(get);
    }

    /** A number to type and call; the line of who was missed is the number pad's list of recent calls. */
    private void phonePage(FlowLayout body) {
        if (view.number().isEmpty()) {
            body.child(words(say("phone.no_number"), Theme.WARN));
            body.child(button("phone-get-number", say("setup.get"), Icon.PLUS, Btn.Style.NORMAL,
                    () -> go("getnumber")));
        } else if (view.signal() == 0) {
            offline(body, say("phone.offline"));
        }
        if (missed != null) body.child(words(missed, Theme.BAD).centred());
        if (ongoing(view.call())) {
            pin(big("return-call", Parts.Art.of(Icon.PHONE), say("home.return_call"), GREEN, () -> {
                hiddenCall = "";
                navigate();
            }));
            body.child(words(say("dial.holds"), Theme.MUTED).centred());
        }
        keypad(body, form);
        redial(body, view.recents());
        body.child(words(say("dial.pickup"), Theme.MUTED).centred());
    }

    private void sawMissed() {
        // The line stays while the pad is open, over a change of the window's size too.
        if (view.prefs().missed() == 0) return;
        view.recents().stream().filter(r -> !r.outgoing() && !r.answered()).findFirst()
                .ifPresent(r -> missed = say("phone.missed", caller(r)));
        send(new PhoneAction.SeenMissed());
    }

    /** A number as the phone stores it: blocked numbers are kept without its own domain. */
    @Override
    List<Pick> pickList() {
        return view.contacts().stream().map(c -> new Pick(c.name(), c.number())).toList();
    }

    @Override
    void openKeypad() {
        go("phone", "");
    }

    @Override
    boolean canText() {
        return true;
    }

    @Override
    void text(String peer) {
        go("compose", peer);
    }

    private void call(String number) {
        send(new PhoneAction.Dial(number));
        hiddenCall = "";
    }

    /** Why nothing gets through, and the way to the networks which would change that. */
    private void offline(FlowLayout body, Component why) {
        body.child(words(why, Theme.WARN));
        body.child(button("offline-networks", say("setup.networks"), Icon.WIFI, Btn.Style.NORMAL,
                () -> go("networks")));
    }

    /** The received texts, newest first; one which did not go out is there too, so that it is seen. */
    private void messagesPage(FlowLayout body) {
        if (view.signal() == 0) offline(body, say("messages.offline"));
        if (view.texts().isEmpty()) {
            body.child(empty(Icon.PENCIL, say("messages.empty"), say("messages.empty.tip")));
            return;
        }
        for (var message : view.texts()) {
            var row = new Parts.Row(from(message), () -> go("text", message.key() + " " + message.peer()));
            row.initial(message.verified() ? message.name() : "");
            row.subtitle(message.failed() ? say("messages.failed") : lit(message.text().replace('\n', ' ')),
                    message.failed() ? Theme.BAD : message.unread() ? Theme.TEXT : Theme.MUTED);
            row.side(when(message.at())).badge(message.unread() ? 1 : 0);
            row.id("text-" + message.key());
            body.child(row);
        }
    }

    /** Who a text is from or to: never a contact's name for a sender the exchange did not prove. */
    private Component from(PhoneView.TextRow message) {
        if (message.failed()) return display(message.peer());
        return message.verified() ? say("caller.verified", display(message.peer()))
                : say("caller.unverified", lit(shown(message.peer())));
    }

    private void textPage(FlowLayout body, String arg) {
        var message = textRow(arg);
        if (message == null) {
            body.child(words(say("messages.gone"), Theme.MUTED).centred());
            return;
        }
        var card = card();
        card.child(words(from(message), message.verified() || message.failed() ? Theme.TEXT : Theme.WARN));
        card.child(words(lit(message.text()), Theme.TEXT));
        card.child(words(message.failed() ? say("messages.failed_because", reason(message.error()))
                : message.verified() ? when(message.at()) : say("messages.unverified", when(message.at())),
                message.failed() ? Theme.BAD : Theme.MUTED));
        if (!message.verified() && !message.failed()) {
            card.child(words(say("messages.unverified.tip", lit(message.address())), Theme.MUTED));
        }
        body.child(card);
        var delete = button("delete-message", say("messages.delete"), Icon.TRASH, Btn.Style.DANGER,
                () -> send(new PhoneAction.DeleteMessage(message.key()), this::pop, null));
        var reply = big("reply", Parts.Art.of(PixelIcons.SEND), say("messages.reply"), GREEN, () -> {
            pendingText = message.failed() ? message.text() : "";
            go("compose", message.peer());
        });
        pin(columns(delete, reply));
    }

    /** Opens a new text which begins with these words; the holder says to whom. */
    void compose(String text) {
        pendingText = text;
        go("compose", "");
    }

    private void composePage(FlowLayout body, String to) {
        if (!pendingText.isEmpty()) {
            form.put("text", pendingText);
            pendingText = "";
        }
        if (!form.containsKey("to")) form.put("to", to);
        var problem = Txt.wrapped(Component.empty(), Theme.BAD);
        var send = big("send-new", Parts.Art.of(PixelIcons.SEND), say("messages.send"), GREEN, () -> submit("text"));
        Runnable check = () -> {
            var target = form.getOrDefault("to", "").strip();
            var text = form.getOrDefault("text", "");
            boolean badTarget = !target.isEmpty() && PhoneNames.parse(target) == null;
            boolean tooLong = text.getBytes(StandardCharsets.UTF_8).length > MAX_MESSAGE;
            problem.text(badTarget ? say("invalid.number") : tooLong ? say("messages.too_long") : Component.empty());
            send.enabled(!target.isEmpty() && !badTarget && !text.isBlank() && !tooLong);
        };
        field(body, "to", say("messages.to"), say("number.tip"), form, 128, say("dial.hint"), v -> check.run());
        // The field is one line: a longer text, such as one a page filled in, is shown whole under it.
        var whole = Txt.wrapped(Component.empty(), Theme.MUTED);
        field(body, "text", say("messages.text"), say("messages.field.tip"), form, MAX_MESSAGE, say("messages.hint"),
                v -> {
                    whole.text(wholeText(v));
                    check.run();
                });
        whole.text(wholeText(form.getOrDefault("text", "")));
        whole.id("text-whole");
        body.child(whole);
        body.child(problem);
        pin(send);
        check.run();
        if (!view.contacts().isEmpty()) body.child(Txt.line(say("messages.pick"), Theme.MUTED));
        for (var contact : view.contacts()) {
            var row = new Parts.Row(lit(contact.name()), () -> {
                var box = (io.wispforest.owo.ui.component.TextBoxComponent) find("to-box");
                box.setValue(contact.number());
            });
            row.initial(contact.name()).subtitle(lit(contact.number()));
            row.id("pick-" + contact.id());
            body.child(row);
        }
    }

    private Component wholeText(String text) {
        return Parts.font().width(text) > screenColumn().width() - 24 ? lit(text) : Component.empty();
    }

    @Override
    void submit(String focused) {
        var route = route();
        switch (route.page()) {
            case "compose" -> {
                var target = form.getOrDefault("to", "").strip();
                var text = form.getOrDefault("text", "");
                if (PhoneNames.parse(target) == null || text.isBlank()) return;
                send(new PhoneAction.Send(target, text), () -> {
                    pop();
                }, null);
            }
            case "web" -> {
                if (focused.equals("url")) {
                    var url = form.getOrDefault("url", "").strip();
                    urlDraft = null;
                    if (!url.isEmpty()) send(new PhoneAction.Navigate(url));
                    uiAdapter().rootComponent.focusHandler().focus(null, null);
                } else if (focused.equals("websearch")) {
                    setup.search();
                } else if (focused.startsWith("p") && sendPhoneForm(focused)) {
                    return;
                } else if (focused.matches("f\\d+-\\d+")) {
                    int index = Integer.parseInt(focused.substring(1, focused.indexOf('-')));
                    if (index < view.web().forms().size()) {
                        var fields = view.web().forms().get(index).fields();
                        int submitter = -1;
                        for (int i = fields.size() - 1; i >= 0; i--) {
                            if (fields.get(i).type().equals("submit")) submitter = i;
                        }
                        submitForm(view.web(), index, submitter);
                    }
                }
            }
            case "phone" -> dial(form);
            case "edit" -> saveContact(route.arg());
            case "join" -> join(route.arg());
            case "getnumber" -> send(new PhoneAction.SignUp(form.getOrDefault("exchange", ""),
                    form.getOrDefault("name", "")));
            case "bookmark" -> saveBookmark(route.arg());
            case "search" -> setup.saveEngine();
            case "sim" -> sim.activate();
            case "suggest" -> suggest.save();
            case "manual" -> saveNumber();
            default -> {
            }
        }
    }

    private io.wispforest.owo.ui.core.OwoUIAdapter<FlowLayout> uiAdapter() {
        return uiAdapter;
    }

    /** A number as conversations are keyed: without this phone's own domain. */
    private String local(String number) {
        var at = "@" + view.domain();
        return !view.domain().isEmpty() && number.endsWith(at) ? number.substring(0, number.length() - at.length())
                : number;
    }

    /** The stored contacts, a page of Settings: change one through its form, or delete it. */
    private void contactsPage(FlowLayout body) {
        if (view.contacts().isEmpty()) {
            body.child(empty(Icon.PLUS, say("contacts.empty"), say("contacts.empty.tip")));
        }
        for (var contact : view.contacts()) {
            var row = new Parts.Row(lit(contact.name()), () -> go("edit", String.valueOf(contact.id())));
            row.initial(contact.name()).subtitle(lit(contact.number()));
            row.id("contact-" + contact.id());
            body.child(withButton(row, mini("contact-delete-" + contact.id(), Parts.Art.of(Icon.TRASH),
                    say("delete"), () -> confirm(say("contacts.delete.confirm", lit(contact.name())), say("delete"),
                            () -> send(new PhoneAction.DeleteContact(contact.id()), null,
                                    () -> send(new PhoneAction.SaveContact(0, contact.name(), contact.number(),
                                            contact.note())))))));
        }
    }

    private static Component nameProblem(String name) {
        return name.strip().isEmpty() ? say("invalid.name_empty") : null;
    }

    private static Component numberProblem(String number) {
        return number.strip().isEmpty() || PhoneNames.parse(number.strip()) == null ? say("invalid.number") : null;
    }

    private void editPage(FlowLayout body, String arg) {
        var parts = arg.split(" ", 2);
        var contact = contact(parts[0]);
        seed("name", contact == null ? linkName : contact.name());
        seed("number", contact == null ? parts.length > 1 ? parts[1] : linkNumber : contact.number());
        // Filled in but not saved: leaving asks first.
        if (!linkNumber.isEmpty() || !linkName.isEmpty()) {
            initial.put("name", "");
            initial.put("number", "");
            linkName = linkNumber = "";
        }
        seed("note", contact == null ? "" : contact.note());
        var problem = Txt.wrapped(Component.empty(), Theme.BAD);
        var save = big("save", Parts.Art.of(Icon.CHECK), say("save"), GREEN, () -> saveContact(arg));
        Runnable check = () -> {
            var wrong = nameProblem(form.getOrDefault("name", ""));
            if (wrong == null) wrong = numberProblem(form.getOrDefault("number", ""));
            // A new form is not scolded before anything is typed.
            problem.text(wrong == null || form.getOrDefault("name", "").isEmpty()
                    && form.getOrDefault("number", "").isEmpty() ? Component.empty() : wrong);
            save.enabled(wrong == null);
        };
        field(body, "name", say("field.name"), say("field.name.tip"), form, 32, null, v -> check.run());
        field(body, "number", say("field.number"), say("number.tip"), form, 128, say("dial.hint"), v -> check.run());
        field(body, "note", say("field.note"), say("field.note.tip"), form, 100, say("optional"), v -> check.run());
        body.child(problem);
        pin(save);
        pin(button("cancel", Theme.t("cancel"), null, Btn.Style.NORMAL, this::pressBack));
        check.run();
    }

    void seed(String key, String value) {
        if (!form.containsKey(key)) {
            form.put(key, value);
            initial.put(key, value);
        }
    }

    private void saveContact(String arg) {
        var id = Integer.parseInt(arg.split(" ", 2)[0]);
        var name = form.getOrDefault("name", "");
        var number = form.getOrDefault("number", "");
        if (nameProblem(name) != null || numberProblem(number) != null) return;
        send(new PhoneAction.SaveContact(id, name.strip(), number.strip(), form.getOrDefault("note", "").strip()),
                this::pop, null);
    }

    // ---- web ----

    /** The address bar, under back, forward and reload. */
    @Override
    void buildSubheader(FlowLayout subheader) {
        if (pageName().equals("confirm")) confirmPage.subheader(subheader);
        if (!pageName().equals("web")) return;
        // What is drawn now: the next page rebuilds the bar when its padlock differs from this.
        lockKey = lockKey();
        if (!view.web().app().isEmpty()) return;
        form.put("url", urlDraft != null ? urlDraft : view.web().address());
        if (view.web().secure()) {
            var row = line();
            row.child(new Parts.Mini(Parts.Art.of(PixelIcons.LOCK), say("lock.tip"), () -> Theme.GOOD,
                    this::padlockSheet).id("padlock"));
            var holder = Containers.verticalFlow(Sizing.expand(), Sizing.content());
            field(holder, "url", null, say("web.address.tip"), form, 256, say("web.address.hint"), null);
            row.child(holder);
            subheader.child(row);
            var business = business();
            if (business != null) {
                // Never the name without the domain which was proven.
                var line = Txt.wrapped(say("lock.business", lit(business.name()), lit(host())), Theme.GOOD);
                line.id("business");
                subheader.child(line);
            }
        } else {
            field(subheader, "url", null, say("web.address.tip"), form, 256, say("web.address.hint"), null);
        }
        webBar();
    }

    /** The address bar follows the page unless the player is typing in it. */
    private void webBar() {
        if (uiAdapter == null || !pageName().equals("web")) return;
        var address = view.web().address();
        if (urlDraft != null && !address.isEmpty() && !address.equals(draftFor)) urlDraft = null;
        if (urlDraft == null && find("url-box") instanceof io.wispforest.owo.ui.component.TextBoxComponent box) {
            if (!box.isFocused() && !box.getValue().equals(view.web().address())) {
                box.setValue(view.web().address());
                box.moveCursorToStart(false);
            }
        }
        if (find("web-back") instanceof Parts.Mini back) back.enabled(view.web().canBack());
        if (find("web-forward") instanceof Parts.Mini forward) forward.enabled(view.web().canForward());
    }

    private void webPage(FlowLayout body) {
        var web = view.web();
        if (web.address().isEmpty()) {
            startPage(body);
            return;
        }
        if (web.blocks().isEmpty()) {
            body.child(empty(Icon.GLOBE, say("web.loading"), lit(web.address())));
            return;
        }
        var page = Containers.verticalFlow(Sizing.fill(100), Sizing.content());
        page.gap(4);
        page.padding(Insets.of(5));
        page.surface(Theme.panel(0xF0141922));
        for (int b = 0; b < web.blocks().size(); b++) block(page, web, b);
        body.child(page);
        if (web.error().equals("restricted")) offerSignUp();
    }

    private void startPage(FlowLayout body) {
        if (view.signal() == 0) offline(body, say("web.offline"));
        suggest.homeButton(body);
        setup.searchBox(body);
        suggest.rows(body);
        // The first time: what to do, as nothing is listed by itself.
        if (view.bookmarks().isEmpty() && view.web().recent().isEmpty() && suggest.view().chosenHome().isEmpty()) {
            var help = card();
            help.id("start-help");
            help.child(words(say("web.start.help"), Theme.TEXT));
            body.child(help);
        }
        body.child(Txt.line(say("web.bookmarks"), Theme.MUTED));
        if (view.bookmarks().isEmpty()) body.child(words(say("web.start.no_bookmarks"), Theme.MUTED));
        for (var bookmark : view.bookmarks()) {
            var row = new Parts.Row(lit(bookmark.title()), () -> send(new PhoneAction.Navigate(bookmark.url())));
            row.art(Parts.Art.of(PixelIcons.STAR), 0xFF6B63C9).subtitle(lit(bookmark.url()));
            row.id("start-" + bookmark.id());
            body.child(withButton(row, mini("start-edit-" + bookmark.id(), Parts.Art.of(Icon.PENCIL), say("edit"),
                    () -> go("bookmark", String.valueOf(bookmark.id())))));
        }
        if (!view.bookmarks().isEmpty()) {
            body.child(button("all-bookmarks", say("web.all_bookmarks"), null, Btn.Style.NORMAL,
                    () -> go("bookmarks")));
        }
        body.child(Txt.line(say("web.recent"), Theme.MUTED));
        var recent = view.web().recent();
        if (recent.isEmpty()) body.child(words(say("web.recent.none"), Theme.MUTED));
        for (int i = 0; i < recent.size(); i++) {
            var visit = recent.get(i);
            var row = new Parts.Row(lit(visit.title()), () -> send(new PhoneAction.Navigate(visit.url())));
            row.art(Parts.Art.of(Icon.GLOBE), 0xFF44506A).subtitle(lit(visit.url()));
            row.id("visit-" + i);
            body.child(row);
        }
        if (!recent.isEmpty()) {
            body.child(button("clear-recent", say("web.recent.clear"), Icon.TRASH, Btn.Style.NORMAL,
                    () -> send(new PhoneAction.ClearVisited())));
        }
        // Sent only where the operator keeps the old listing of registered sites.
        if (!view.sites().isEmpty()) body.child(Txt.line(say("web.sites"), Theme.MUTED));
        for (var site : view.sites()) {
            var row = new Parts.Row(lit(site), () -> send(new PhoneAction.Navigate(site)));
            row.art(Parts.Art.of(Icon.GLOBE), 0xFF6B63C9);
            row.id("site-" + site);
            body.child(row);
        }
    }

    private void block(FlowLayout page, PhoneView.WebRow web, int index) {
        var block = web.blocks().get(index);
        switch (block.kind()) {
            case "HEADING", "SUBHEADING", "TEXT", "ITEM", "PREFORMATTED" -> {
                var runs = new ArrayList<Parts.Rich.Run>();
                if (block.kind().equals("ITEM")) runs.add(new Parts.Rich.Run("\u2022 ", ""));
                for (var span : block.spans()) runs.add(new Parts.Rich.Run(span.text(), span.link()));
                int colour = switch (block.kind()) {
                    case "HEADING" -> ACCENT;
                    case "SUBHEADING" -> 0xFFFFFFFF;
                    default -> 0xFFD5DBE8;
                };
                var rich = new Parts.Rich(runs, colour, this::follow);
                rich.id("block-" + index);
                page.child(rich);
            }
            case "TABLE" -> {
                // Spans are there only for a table with links: its rows as runs, each ended by a new line.
                if (block.spans().isEmpty()) {
                    for (var row : block.rows()) page.child(words(lit(String.join("  |  ", row)), 0xFFD5DBE8));
                    return;
                }
                var runs = new ArrayList<Parts.Rich.Run>();
                int rows = 0;
                for (var span : block.spans()) {
                    if (!span.text().equals("\n")) {
                        runs.add(new Parts.Rich.Run(span.text(), span.link()));
                        continue;
                    }
                    var row = new Parts.Rich(List.copyOf(runs), 0xFFD5DBE8, this::follow);
                    row.id("block-" + index + "-" + rows++);
                    page.child(row);
                    runs.clear();
                }
            }
            case "IMAGE" -> {
                if (block.width() > 0) {
                    var picture = new Parts.Picture(block.width(), block.text(), block.fg(), block.bg());
                    picture.id("block-" + index);
                    block.spans().stream().map(PhoneView.SpanRow::link).filter(l -> !l.isEmpty()).findFirst()
                            .ifPresent(to -> {
                                picture.cursorStyle(CursorStyle.HAND);
                                picture.mouseDown().subscribe((x, y, button) -> {
                                    follow(to);
                                    return true;
                                });
                            });
                    page.child(picture);
                } else {
                    var alt = new StringBuilder();
                    block.spans().forEach(s -> alt.append(s.text()));
                    page.child(words(say("web.picture", lit(alt.toString())), Theme.MUTED));
                }
            }
            case "RULE" -> {
                var rule = Containers.verticalFlow(Sizing.fill(100), Sizing.fixed(1));
                rule.surface(Surface.flat(0xFF3A465C));
                page.child(rule);
            }
            case "FIELD" -> webField(page, web, block.form(), block.field());
            default -> {
            }
        }
    }

    private void webField(FlowLayout page, PhoneView.WebRow web, int formIndex, int fieldIndex) {
        if (formIndex < 0 || formIndex >= web.forms().size()) return;
        var fields = web.forms().get(formIndex).fields();
        if (fieldIndex < 0 || fieldIndex >= fields.size()) return;
        var field = fields.get(fieldIndex);
        var form = tab().fields;
        var id = fieldKey(web.forms().get(formIndex), formIndex, fieldIndex);
        var label = lit(field.label().isEmpty() ? field.name() : field.label());
        // A page which wrote the words above the box has named it: the field's own name is not for reading.
        boolean named = (field.label().isEmpty() || field.label().equals(field.name())) && wordsBefore(web, formIndex,
                fieldIndex);
        switch (field.type()) {
            case "hidden" -> {
            }
            case "submit" -> page.child(button(id, lit(field.value().isEmpty() ? "OK" : field.value()), null,
                    Btn.Style.PRIMARY, () -> submitForm(web, formIndex, fieldIndex)));
            case "checkbox", "radio" -> {
                var key = id;
                form.putIfAbsent(key, field.checked() ? "on" : "");
                var row = line();
                var toggle = new Toggle(!form.get(key).isEmpty(), ACCENT, on -> {
                    form.put(key, on ? "on" : "");
                    if (on && field.type().equals("radio")) {
                        for (int i = 0; i < fields.size(); i++) {
                            if (i != fieldIndex && fields.get(i).name().equals(field.name())) {
                                form.put(fieldKey(web.forms().get(formIndex), formIndex, i), "");
                            }
                        }
                        rebuildBody();
                    }
                });
                toggle.id(id);
                row.child(toggle);
                var words = Containers.verticalFlow(Sizing.expand(), Sizing.content());
                words.child(words(label, Theme.TEXT));
                row.child(words);
                page.child(row);
            }
            case "select" -> {
                form.putIfAbsent(id, field.value());
                var current = field.options().stream().filter(o -> o.value().equals(form.get(id)))
                        .map(PhoneView.OptionRow::label).findFirst().orElse(form.get(id));
                if (!named) page.child(Txt.line(label, Theme.MUTED));
                page.child(button(id, lit(current + "  \u25BE"), null, Btn.Style.NORMAL, () -> sheet(box -> {
                    for (var option : field.options()) {
                        box.child(button("option-" + option.value(), lit(option.label()), null, Btn.Style.NORMAL, () -> {
                            form.put(id, option.value());
                            closeSheet();
                            rebuildBody();
                        }));
                    }
                })));
            }
            case Senses.LOCATION, Senses.SIGNAL, Senses.ITEM -> senses.field(page, web, formIndex, fieldIndex,
                    named ? null : label, form);
            default -> {
                form.putIfAbsent(id, field.value());
                var input = field(page, id, named ? null : label, null, form, 2000, null, null);
                if (field.type().equals("password")) {
                    secrets.add(id);
                    masked(input);
                }
            }
        }
    }

    /** Whether the nearest thing on the page above this field, hidden fields aside, is a line of words. */
    private static boolean wordsBefore(PhoneView.WebRow web, int form, int field) {
        var blocks = web.blocks();
        int at = 0;
        while (at < blocks.size() && !(blocks.get(at).kind().equals("FIELD") && blocks.get(at).form() == form
                && blocks.get(at).field() == field)) at++;
        while (--at >= 0) {
            var block = blocks.get(at);
            if (block.kind().equals("TEXT")) return block.spans().stream().anyMatch(s -> !s.text().isBlank());
            if (!block.kind().equals("FIELD") || block.form() != form
                    || !web.forms().get(form).fields().get(block.field()).type().equals("hidden")) return false;
        }
        return false;
    }

    /**
     * What typed text of a field is kept under. A phone action's form is known by what it does and carries, not by its
     * place, so that a new row in a list does not move what was typed to another; and never by the same name as a
     * form which goes to a site.
     */
    private static String fieldKey(PhoneView.FormRow form, int formIndex, int fieldIndex) {
        if (form.action().isEmpty()) return "f" + formIndex + "-" + fieldIndex;
        var mark = new StringBuilder(form.action());
        for (var field : form.fields()) {
            if (field.type().equals("hidden")) mark.append('|').append(field.name()).append('=').append(field.value());
        }
        return "p" + Integer.toHexString(mark.toString().hashCode()) + "-" + fieldIndex;
    }

    private void submitForm(PhoneView.WebRow web, int formIndex, int submitter) {
        if (!web.forms().get(formIndex).action().isEmpty()) {
            act(web.forms().get(formIndex), formIndex, submitter);
            return;
        }
        var form = tab().fields;
        var values = new ArrayList<PhoneAction.Value>();
        var fields = web.forms().get(formIndex).fields();
        for (int i = 0; i < fields.size(); i++) {
            var value = form.get("f" + formIndex + "-" + i);
            if (value == null) continue;
            var type = fields.get(i).type();
            if ((type.equals("checkbox") || type.equals("radio")) && value.isEmpty()) continue;
            values.add(new PhoneAction.Value(i, value));
        }
        send(new PhoneAction.Submit(web.address(), formIndex, values, submitter));
    }

    /** Enter in a field of a phone action's form sends it with its first button. */
    private boolean sendPhoneForm(String focused) {
        var forms = view.web().forms();
        for (int f = 0; f < forms.size(); f++) {
            var fields = forms.get(f).fields();
            for (int i = 0; i < fields.size(); i++) {
                if (forms.get(f).action().isEmpty() || !fieldKey(forms.get(f), f, i).equals(focused)) continue;
                int submitter = -1;
                for (int k = fields.size() - 1; k >= 0; k--) {
                    if (fields.get(k).type().equals("submit")) submitter = k;
                }
                act(forms.get(f), f, submitter);
                return true;
            }
        }
        return false;
    }

    /** A phone action's form, with its fields by name. */
    private void act(PhoneView.FormRow row, int formIndex, int submitter) {
        var typed = tab().fields;
        var values = new LinkedHashMap<String, String>();
        var keys = new ArrayList<String>();
        for (int i = 0; i < row.fields().size(); i++) {
            var field = row.fields().get(i);
            var key = fieldKey(row, formIndex, i);
            keys.add(key);
            if (field.name().isEmpty()) continue;
            var given = typed.get(key);
            switch (field.type()) {
                case "hidden" -> values.put(field.name(), field.value());
                case "submit" -> {
                    if (i == submitter) values.put(field.name(), field.value());
                }
                case "checkbox", "radio" -> {
                    if (given != null ? !given.isEmpty() : field.checked()) values.put(field.name(), field.value());
                }
                default -> values.put(field.name(), given != null ? given : field.value());
            }
        }
        actions.run(row.action(), values, () -> {
            tab().fields.keySet().removeAll(keys);
            rebuildBody();
        });
    }

    private void bookmarksPage(FlowLayout body) {
        if (view.bookmarks().isEmpty()) {
            body.child(empty(Icon.PLUS, say("web.no_bookmarks"), say("web.no_bookmarks.tip")));
        }
        var list = view.bookmarks();
        for (int i = 0; i < list.size(); i++) {
            var bookmark = list.get(i);
            var card = card();
            var row = new Parts.Row(lit(bookmark.title()), () -> {
                pop();
                send(new PhoneAction.Navigate(bookmark.url()));
            });
            row.art(Parts.Art.of(PixelIcons.STAR), 0xFF6B63C9).subtitle(lit(bookmark.url()));
            row.id("open-" + bookmark.id());
            card.child(row);
            var actions = line();
            actions.horizontalAlignment(HorizontalAlignment.RIGHT);
            var up = mini("up-" + bookmark.id(), Parts.Art.of(Icon.UP), say("web.up"),
                    () -> send(new PhoneAction.MoveBookmark(bookmark.id(), -1)));
            up.enabled(i > 0);
            var down = mini("down-" + bookmark.id(), Parts.Art.of(Icon.DOWN), say("web.down"),
                    () -> send(new PhoneAction.MoveBookmark(bookmark.id(), 1)));
            down.enabled(i < list.size() - 1);
            actions.child(up);
            actions.child(down);
            actions.child(mini("edit-" + bookmark.id(), Parts.Art.of(Icon.PENCIL), say("edit"),
                    () -> go("bookmark", String.valueOf(bookmark.id()))));
            actions.child(mini("delete-" + bookmark.id(), Parts.Art.of(Icon.TRASH), say("delete"),
                    () -> confirm(say("web.delete.confirm", lit(bookmark.title())), say("delete"),
                            () -> send(new PhoneAction.DeleteBookmark(bookmark.id()), () -> {
                            }, () -> send(new PhoneAction.SaveBookmark(0, bookmark.title(), bookmark.url()))))));
            card.child(actions);
            body.child(card);
        }
        pin(button("add-bookmark", say("web.add_bookmark"), Icon.PLUS, Btn.Style.PRIMARY,
                () -> go("bookmark", "0")));
        body.child(button("clear-cookies", say("web.clear_cookies"), Icon.RESET, Btn.Style.NORMAL,
                () -> confirm(say("web.clear_cookies.confirm"), say("web.clear_cookies"),
                        () -> send(new PhoneAction.ClearCookies()))));
    }

    private void bookmarkPage(FlowLayout body, String id) {
        var bookmark = view.bookmarks().stream().filter(b -> String.valueOf(b.id()).equals(id)).findFirst()
                .orElse(null);
        seed("title", bookmark == null ? "" : bookmark.title());
        seed("url", bookmark == null ? "" : bookmark.url());
        var save = big("save", Parts.Art.of(Icon.CHECK), say("save"), GREEN, () -> saveBookmark(id));
        field(body, "title", say("field.title"), say("field.title.tip"), form, 48, say("optional"), null);
        field(body, "url", say("field.url"), say("web.address.tip"), form, 256, say("web.address.hint"),
                v -> save.enabled(!v.isBlank()));
        save.enabled(!form.getOrDefault("url", "").isBlank());
        pin(save);
        pin(button("cancel", Theme.t("cancel"), null, Btn.Style.NORMAL, this::pressBack));
    }

    private void saveBookmark(String id) {
        var url = form.getOrDefault("url", "").strip();
        if (url.isEmpty()) return;
        send(new PhoneAction.SaveBookmark(Integer.parseInt(id), form.getOrDefault("title", "").strip(), url),
                this::pop, null);
    }

    // ---- secure sites ----

    private String host() {
        var url = dev.trunkline.mod.cell.web.WebUrl.parse(view.web().securePage());
        return url == null ? "" : url.host();
    }

    private PhoneView.VoucherRow business() {
        return view.web().vouchers().stream().filter(v -> v.trusted()).findFirst().orElse(null);
    }

    private String lockKey() {
        var business = business();
        return view.web().app() + " " + view.web().secure() + " " + (business == null ? "" : business.name() + " " + host());
    }

    private void padlockSheet() {
        var host = host();
        sheet(box -> {
            box.child(new IconView(Icon.CHECK, Theme.GOOD));
            box.child(words(say("lock.title"), Theme.GOOD).centred());
            box.child(words(lit(host), Theme.TEXT).centred());
            box.child(words(say("lock.text"), Theme.MUTED));
            for (var voucher : view.web().vouchers()) {
                var authority = lit(voucher.authority());
                if (voucher.trusted()) {
                    box.child(words(say("lock.vouched", lit(voucher.name()), authority), Theme.TEXT));
                    box.child(button("distrust-" + voucher.authority(), say("lock.distrust", authority), null,
                            Btn.Style.NORMAL, () -> {
                                closeSheet();
                                send(new PhoneAction.Distrust(voucher.authority()));
                            }));
                } else {
                    box.child(words(say("lock.offers", authority), Theme.MUTED));
                    box.child(button("trust-" + voucher.authority(), say("lock.trust", authority), null,
                            Btn.Style.NORMAL, () -> confirm(say("lock.trust.confirm", authority),
                                    say("lock.trust.yes"),
                                    () -> send(new PhoneAction.Trust(voucher.authority())))));
                }
            }
            // An app in full screen is installed already, and has no toolbar: its page menu is here.
            if (view.web().app().isEmpty()) {
                box.child(button("install-app", say("lock.install"), Icon.PLUS, Btn.Style.NORMAL, () -> {
                    closeSheet();
                    apps.look(view.web().securePage());
                }));
            } else {
                pageMenu(box);
            }
            box.child(button("sheet-ok", Theme.t("got_it"), null, Btn.Style.PRIMARY, this::closeSheet));
        });
    }

    /** A tap on the page's "Set up this phone" link, for the client tests. */
    public void offerSetup(String link) {
        follow(link);
    }

    /** The number pad with this number. */
    void fillKeypad(String number) {
        openKeypad();
        form.put("number", number);
        rebuildBody();
    }

    /** A new text to this number. */
    void fillText(String number, String body) {
        pendingText = body;
        go("compose", number);
    }

    /** A new contact. */
    void fillContact(String number, String name) {
        linkNumber = number;
        linkName = name;
        go("edit", "0");
    }

    /** A link on a page: another page, one of the phone's own screens filled in, or a secure site's offer. */
    private void follow(String url) {
        if (url.startsWith("#")) {
            send(new PhoneAction.AppScreen(view.web().address(), url.substring(1)));
            return;
        }
        if (PhoneTools.isAction(url) && (view.web().allowed() >= 0 || PhoneLink.parse(url) == null)) {
            actions.link(url);
            return;
        }
        var join = "trunkline:join?code=";
        if (url.startsWith(join)) {
            setup.offered(view.web().securePage(), url.substring(join.length()));
            return;
        }
        var notify = "trunkline:notify?code=";
        if (url.startsWith(notify)) {
            // What a page asks of this phone counts only when the page's address was proven.
            if (view.web().secure()) apps.link(view.web().securePage(), url.substring(notify.length()), host());
            return;
        }
        var link = PhoneLink.parse(url);
        if (link == null) {
            if (!PhoneLink.phoneScheme(url)) send(new PhoneAction.Navigate(url));
            return;
        }
        if (link.secureOnly() && !view.web().secure()) return;
        switch (link.kind()) {
            case TEL -> fillKeypad(link.first());
            case SMS -> fillText(link.first(), link.second());
            case CONTACT -> fillContact(link.first(), link.second());
            case INSTALL -> apps.look(view.web().securePage(), link.first(), link.second());
            case CONFIRM -> {
                var id = link.first();
                sendOrElse(new PhoneAction.OpenConfirm(view.web().securePage(), id), () -> go("confirm", id),
                        key -> toast(message(key), false, null));
            }
        }
    }

    /** A question with its two keys, and the PIN pad over them if a PIN is asked for. */
    void pinSheet(io.wispforest.owo.ui.core.Component question, Component yesLabel, boolean locked,
            java.util.function.BiConsumer<String, Consumer<String>> answer) {
        sheet(box -> {
            box.child(question);
            var yes = button("sheet-yes", yesLabel, null, Btn.Style.PRIMARY, () -> {
                var pin = form.getOrDefault("pin", "");
                form.remove("pin");
                closeSheet();
                answer.accept(pin, key -> {
                    if (!key.contains(".pin_")) {
                        toast(message(key), false, null);
                        return;
                    }
                    pinRefused(key);
                    pinSheet(question, yesLabel, locked, answer);
                });
            });
            if (locked) {
                yes.enabled(pinReady(form.getOrDefault("pin", "")));
                box.child(pinPad("pin", 16, () -> say("pin.field"), v -> yes.enabled(pinReady(v)), () -> {
                    if (yes.enabled()) yes.onKeyPress(GLFW.GLFW_KEY_ENTER, 0, 0);
                }));
            }
            box.child(columns(button("sheet-no", Theme.t("cancel"), null, Btn.Style.NORMAL, this::closeSheet), yes));
        });
    }

    private void trustedPage(FlowLayout body) {
        body.child(words(say("trusted.text"), Theme.MUTED));
        if (view.trusted().isEmpty()) {
            body.child(empty(Icon.LOCK, say("trusted.empty"), say("trusted.empty.tip")));
        }
        for (var authority : view.trusted()) {
            var row = new Parts.Row(lit(authority), () -> confirm(say("trusted.remove.confirm", lit(authority)),
                    say("delete"), () -> send(new PhoneAction.Distrust(authority))));
            row.art(Parts.Art.of(PixelIcons.LOCK), GREEN);
            row.id("trusted-" + authority);
            body.child(row);
        }
    }

    // ---- the PIN ----

    private boolean pinReady(String typed) {
        return view.confirm().pinWait() == 0 && typed.length() >= ApprovalPin.MIN_DIGITS;
    }

    private void pinRefused(String key) {
        padError = message(key);
        shakenAt = System.currentTimeMillis();
    }

    /** Keys as large as the phone's screen has room for. */
    private int keyHeight() {
        return Math.clamp((screenColumn().height() - 145) / 4, 12, 24);
    }

    /**
     * A PIN pad which types into {@code form[id]}. The digits are never drawn, kept with the phone or restored.
     * The line under the dots says how long to wait, else what was wrong, else {@code idle}.
     */
    PinPad pinPad(String id, int keys, Supplier<Component> idle, Consumer<String> changed, Runnable enter) {
        secrets.add(id);
        BooleanSupplier locked = () -> view.confirm().pinWait() > 0;
        var out = new PinPad(Math.min(keys, keyHeight()), () -> form.getOrDefault(id, ""), value -> {
            form.put(id, value);
            padError = null;
            changed.accept(value);
        }, enter, locked, () -> {
            if (locked.getAsBoolean()) {
                long left = Math.max(0, view.confirm().pinWait() - (System.currentTimeMillis() - viewAt) / 1000);
                return say("pin.wait", clock((int) left));
            }
            return padError != null ? padError : idle.get();
        }, () -> locked.getAsBoolean() || padError != null ? Theme.BAD : Theme.MUTED, () -> shakenAt);
        out.id(id);
        return out;
    }

    /** The pad which the keyboard types into: the sheet's if one is up, else the page's. */
    private PinPad activePad() {
        if (uiAdapter == null) return null;
        var all = new ArrayList<io.wispforest.owo.ui.core.Component>();
        topLayer().collectDescendants(all);
        for (var one : all) if (one instanceof PinPad pad) return pad;
        return null;
    }

    @Override
    public boolean charTyped(char typed, int modifiers) {
        var pad = activePad();
        if (pad == null) return super.charTyped(typed, modifiers);
        pad.type(typed);
        return true;
    }

    /**
     * Esc puts the phone away from any page; the arrow at the bottom is what goes back. Backspace and Enter go to a
     * PIN pad on screen, and its digits come through {@link #charTyped}.
     */
    @Override
    public boolean keyPressed(int key, int scan, int modifiers) {
        if (key == GLFW.GLFW_KEY_ESCAPE && uiAdapter != null && !sheetOpen()) {
            onClose();
            return true;
        }
        var pad = activePad();
        if (pad != null) {
            if (key == GLFW.GLFW_KEY_BACKSPACE) {
                pad.erase();
                return true;
            }
            var focused = uiAdapter.rootComponent.focusHandler().focused();
            if ((key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER) && focused == null) {
                pad.enter();
                return true;
            }
        }
        return super.keyPressed(key, scan, modifiers);
    }

    /** One pad, one step at a time: the current PIN if there is one, the new one, and the new one again. */
    private void pinPage(FlowLayout body) {
        boolean set = view.confirm().pin();
        if (!set && pinStep.equals("old")) pinStep = "new";
        var id = "pin-" + pinStep;
        var block = Containers.verticalFlow(Sizing.fill(100), Sizing.content());
        block.gap(4);
        var heading = words(say(switch (pinStep) {
            case "old" -> "pin.current";
            case "new" -> "pin.new";
            default -> "pin.again";
        }), Theme.TEXT).centred();
        heading.id("pin-step");
        block.child(heading);
        Component limits = say("pin.limits");
        Runnable main;
        Consumer<String> check;
        if (pinStep.equals("old")) {
            var change = big("pin-change", null, say("pin.change"), GREEN, () -> pinStep("new"));
            var remove = big("pin-remove", Parts.Art.of(Icon.TRASH), say("pin.remove"), RED, () -> savePin(""));
            check = typed -> {
                change.enabled(pinReady(typed));
                remove.enabled(pinReady(typed));
            };
            main = () -> {
                if (pinReady(form.getOrDefault("pin-old", ""))) pinStep("new");
            };
            pin(columns(remove.clickOnly(), change.clickOnly()));
        } else if (pinStep.equals("new")) {
            var next = big("pin-next", null, say("pin.next"), GREEN, () -> pinStep("again"));
            check = typed -> next.enabled(typed.length() >= ApprovalPin.MIN_DIGITS);
            main = () -> {
                if (form.getOrDefault("pin-new", "").length() >= ApprovalPin.MIN_DIGITS) pinStep("again");
            };
            pin(next.clickOnly());
        } else {
            var save = big("pin-save", Parts.Art.of(Icon.CHECK), say(set ? "pin.change" : "pin.set"), GREEN,
                    this::saveNewPin);
            check = typed -> save.enabled(typed.length() >= ApprovalPin.MIN_DIGITS);
            main = () -> {
                if (form.getOrDefault("pin-again", "").length() >= ApprovalPin.MIN_DIGITS) saveNewPin();
            };
            pin(save.clickOnly());
        }
        block.child(pinPad(id, keyHeight(), () -> limits, check, main));
        check.accept(form.getOrDefault(id, ""));
        if (!pinStep.equals("again") && set) {
            block.child(button("pin-reset", say("pin.reset"), Icon.RESET, Btn.Style.DANGER,
                    () -> confirm(say("pin.reset.confirm"), say("pin.reset"),
                            () -> confirm(say("pin.reset.again"), say("pin.reset.yes"),
                                    () -> send(new PhoneAction.ResetPin())))));
        }
        fillPage(body, block);
    }

    private void pinStep(String step) {
        pinStep = step;
        padError = null;
        rebuildBody();
    }

    private void saveNewPin() {
        var next = form.getOrDefault("pin-new", "");
        if (next.equals(form.getOrDefault("pin-again", ""))) {
            savePin(next);
            return;
        }
        form.remove("pin-new");
        form.remove("pin-again");
        padError = say("pin.differ");
        shakenAt = System.currentTimeMillis();
        pinStep = "new";
        rebuildBody();
    }

    private void savePin(String next) {
        var current = form.getOrDefault("pin-old", "");
        form.keySet().removeIf(k -> k.startsWith("pin"));
        padError = null;
        pinStep = next.isEmpty() ? "new" : "old";
        rebuildBody();
        sendOrElse(new PhoneAction.SetPin(current, next), null, key -> {
            if (!key.contains(".pin_")) {
                toast(message(key), false, null);
                return;
            }
            pinRefused(key);
            pinStep = view.confirm().pin() ? "old" : "new";
            rebuildBody();
        });
    }

    // ---- settings ----

    private Parts.Row setting(String page, Parts.Art art, int colour, Component value) {
        var row = new Parts.Row(say("title." + page), () -> go(page));
        row.art(art, colour).subtitle(value);
        row.id("set-" + page);
        return row;
    }

    // ---- first steps ----

    /** Each topic, how many steps it has, and the page its button opens ("" for none). */
    private static final String[][] GUIDE = { { "signal", "3", "networks" }, { "number", "3", "getnumber" },
            { "text", "4", "messages" }, { "call", "4", "phone" }, { "calls", "5", "phone" },
            { "quiet", "4", "" }, { "web", "3", "web" }, { "search", "3", "web" }, { "setup", "5", "web" },
            { "apps", "3", "web" },
            { "padlock", "4", "web" }, { "site", "6", "" },
            { "exchange", "4", "" } };

    private Btn guideButton(Runnable action) {
        return button("guide-open", say("title.guide"), Icon.HELP, Btn.Style.NORMAL, action);
    }

    private void homeHelp() {
        sheet(box -> {
            box.child(words(help(), Theme.TEXT));
            box.child(guideButton(() -> {
                closeSheet();
                go("guide");
            }));
            box.child(button("sheet-ok", Theme.t("got_it"), null, Btn.Style.PRIMARY, this::closeSheet));
        });
    }

    private void guidePage(FlowLayout body, String topic) {
        for (var entry : GUIDE) {
            var id = entry[0];
            if (topic.isEmpty()) {
                boolean done = id.equals("signal") && view.signal() > 0
                        || id.equals("number") && !view.number().isEmpty();
                var row = new Parts.Row(say("guide." + id), () -> go("guide", id));
                row.art(Parts.Art.of(done ? Icon.CHECK : Icon.HELP), done ? GREEN : 0xFF44506A);
                row.id("guide-" + id);
                body.child(row);
            } else if (id.equals(topic)) {
                var card = card();
                int steps = Integer.parseInt(entry[1]);
                for (int i = 1; i <= steps; i++) {
                    card.child(words(lit(i + ". ").copy().append(say("guide." + id + "." + i)), Theme.TEXT));
                }
                body.child(card);
                var target = entry[2];
                if (!target.isEmpty()) {
                    pin(big("guide-go", null, say("guide.go." + target), GREEN,
                            () -> go(target)));
                }
            }
        }
    }

    private void settingsPage(FlowLayout body) {
        body.child(setting("guide", Parts.Art.of(Icon.HELP), GREEN, say("guide.short")));
        if (apps.hasDefault(true)) {
            body.child(setting("phone", Parts.Art.of(PixelIcons.HANDSET), GREEN, say("apps.numberpad")));
        }
        if (apps.hasDefault(false)) {
            body.child(setting("messages", Parts.Art.of(PixelIcons.MESSAGE), 0xFF3C8CE0, say("apps.textlist")));
        }
        body.child(setting("networks", Parts.Art.of(Icon.WIFI), 0xFF3C8CE0,
                view.signal() == 0 ? say("status.no_signal") : lit(view.network())));
        body.child(setting("number", Parts.Art.of(Icon.PHONE), GREEN,
                view.number().isEmpty() ? say("number.none") : lit(view.number())));
        body.child(setting("calls", Parts.Art.of(Icon.PHONE), 0xFFB98A2A, view.prefs().dnd() ? say("calls.dnd.on")
                : view.prefs().forwardMode() != 0 ? say("calls.forwarding", lit(view.prefs().forwardTo()))
                : say("calls.short")));
        body.child(setting("contacts", Parts.Art.of(PixelIcons.PERSON), 0xFFD08A3C,
                say("contacts.count", view.contacts().size())));
        body.child(setting("sound", Parts.Art.of(PixelIcons.SPEAKER), 0xFFD08A3C,
                view.silent() ? say("sound.silent") : say("sound.tone." + view.ringtone())));
        body.child(setting("search", Parts.Art.of(Icon.GLOBE), 0xFF6B63C9, setup.view().engine().isEmpty()
                ? say("search.none") : lit(setup.view().engine())));
        body.child(setting("sim", Parts.Art.of(PixelIcons.SIM), 0xFF3F8F6F, sim.summary()));
        body.child(setting("suggest", Parts.Art.of(Icon.HOME), 0xFF4C6EB8, suggest.view().chosenHome().isEmpty()
                ? say("suggest.home.none") : lit(suggest.view().chosenHome())));
        body.child(setting("wallpaper", Parts.Art.of(Icon.EYE), 0xFF6B63C9, wallpaperName(view.wallpaper())));
        body.child(setting("trusted", Parts.Art.of(PixelIcons.LOCK), GREEN,
                view.trusted().isEmpty() ? say("trusted.none") : say("trusted.count", view.trusted().size())));
        body.child(setting("pin", Parts.Art.of(PixelIcons.TICK_BOX), 0xFF2F8F8A,
                say(view.confirm().pin() ? "pin.on" : "pin.off")));
        body.child(setting("about", Parts.Art.of(Icon.HELP), 0xFF6B7486, say("about.short")));
        body.child(button("reset-phone", say("settings.reset"), Icon.TRASH, Btn.Style.DANGER,
                () -> confirm(say("settings.reset.confirm"), say("settings.reset.yes"),
                        () -> send(new PhoneAction.Reset()))));
    }

    private static Parts.Art bars(int signal) {
        return (g, x, y, colour) -> {
            for (int bar = 0; bar < 4; bar++) {
                g.fill(x + bar * 3, y + 9 - bar * 2, x + bar * 3 + 2, y + 11,
                        bar < signal ? 0xFFFFFFFF : 0x60FFFFFF);
            }
        };
    }

    /** Do not disturb, forwarding and the block list. */
    private void callsPage(FlowLayout body) {
        var prefs = view.prefs();
        body.child(button("dnd", say(prefs.dnd() ? "calls.dnd.on" : "calls.dnd.off"), null,
                prefs.dnd() ? Btn.Style.PRIMARY : Btn.Style.NORMAL,
                () -> send(new PhoneAction.Disturb(!prefs.dnd()))));
        body.child(words(say("calls.dnd.tip"), Theme.MUTED));
        body.child(words(say("calls.forward"), Theme.TEXT));
        var mode = form.getOrDefault("forward-mode", String.valueOf(prefs.forwardMode()));
        for (int i = 0; i < 3; i++) {
            var value = String.valueOf(i);
            var choice = new Btn(say("calls.forward." + i), null, Btn.Style.NORMAL, ACCENT, () -> {
                form.put("forward-mode", value);
                rebuildBody();
            }).selected(value.equals(mode));
            choice.id("forward-" + i);
            choice.horizontalSizing(Sizing.fill(100));
            body.child(choice);
        }
        if (!mode.equals("0")) {
            form.putIfAbsent("forward-to", prefs.forwardTo());
            field(body, "forward-to", say("calls.forward.to"), say("dial.tip"), form, 128, say("dial.hint"), null);
        }
        if (prefs.forwardMode() != 0) {
            body.child(words(say(prefs.forwardConfirmed() ? "calls.forward.confirmed" : "calls.forward.pending"),
                    prefs.forwardConfirmed() ? Theme.GOOD : Theme.WARN));
        }
        body.child(words(say("calls.blocked"), Theme.TEXT));
        if (prefs.blocked().isEmpty()) body.child(words(say("calls.blocked.none"), Theme.MUTED));
        for (var number : prefs.blocked()) {
            var row = new Parts.Row(display(number), () -> send(new PhoneAction.Block(number, false)));
            row.art(Parts.Art.of(Icon.CLOSE), RED).subtitle(say("calls.unblock_tap", lit(number)));
            row.id("blocked-" + number);
            body.child(row);
        }
        field(body, "block-number", say("calls.block.number"), say("dial.tip"), form, 128, say("dial.hint"), null);
        body.child(button("block-add", say("block.on"), null, Btn.Style.NORMAL, () -> {
            var number = form.getOrDefault("block-number", "").strip();
            if (!number.isEmpty()) send(new PhoneAction.Block(number, true), () -> {
                form.remove("block-number");
                rebuildBody();
            }, null);
        }));
        pin(big("save-forward", Parts.Art.of(Icon.CHECK), say("calls.forward.save"), GREEN,
                () -> send(new PhoneAction.ForwardCalls(mode.equals("0") ? prefs.forwardTo()
                        : form.getOrDefault("forward-to", "").strip(), Integer.parseInt(mode)))));
    }

    private void networksPage(FlowLayout body) {
        var connected = view.networks().stream().filter(PhoneView.NetworkRow::joined).findFirst().orElse(null);
        var known = view.known().stream().filter(k -> !k.connected()).toList();
        var others = view.networks().stream().filter(n -> !n.joined() && n.known() == 0).toList();
        if (connected != null) {
            body.child(words(say("networks.section.connected"), Theme.MUTED));
            var row = new Parts.Row(lit(connected.ssid()), () -> {
                var entry = knownRow(connected.known());
                if (entry != null) networkSheet(entry);
                else send(new PhoneAction.Join(connected.ref(), connected.ssid(), ""));
            });
            row.art(bars(connected.signal()), GREEN);
            row.subtitle(say("networks.connected", say("networks." + connected.kind())), Theme.GOOD);
            row.id("network-" + connected.ssid());
            body.child(row);
        }
        if (!known.isEmpty()) body.child(words(say("networks.section.known"), Theme.MUTED));
        var used = new HashSet<String>();
        for (var entry : known) {
            var line = line();
            line.gap(2);
            var holder = Containers.verticalFlow(Sizing.expand(), Sizing.content());
            var row = new Parts.Row(lit(entry.ssid()), () -> {
                if (entry.changed() && entry.inRange()) joinKnown(entry);
                else if (entry.inRange()) send(new PhoneAction.ConnectKnown(entry.id()));
                else networkSheet(entry);
            });
            row.art(bars(entry.signal()), 0xFF44506A);
            var state = entry.changed() ? say("networks.changed") : !entry.inRange() ? say("networks.away")
                    : entry.auto() ? say("networks.near") : say("networks.manual_only");
            // What is unusual about it matters more than what kind it is, and there is room for one of the two.
            boolean plain = entry.kind().isEmpty() || entry.changed() || entry.inRange() && !entry.auto();
            row.subtitle(plain ? state : say("networks." + entry.kind()).copy().append(" - ").append(state),
                    entry.changed() ? Theme.WARN : Theme.MUTED);
            var id = used.add(entry.ssid()) ? entry.ssid() : entry.ssid() + "-" + entry.id();
            row.id("known-" + id);
            holder.child(row);
            line.child(holder);
            line.child(mini("network-more-" + id, Parts.Art.of(Icon.GEAR), say("networks.options"),
                    () -> networkSheet(entry)));
            body.child(line);
        }
        if (!others.isEmpty()) body.child(words(say("networks.section.other"), Theme.MUTED));
        for (var network : others) {
            var row = new Parts.Row(lit(network.ssid()), () -> {
                if (!network.carriers().isEmpty()) note(say("networks.carriers." + network.carriers()));
                else if (network.locked()) go("join", network.ref() + "\n" + network.ssid());
                else send(new PhoneAction.Join(network.ref(), network.ssid(), ""));
            });
            row.art(bars(network.signal()), 0xFF44506A);
            var kind = say("networks." + network.kind());
            row.subtitle(!network.carriers().isEmpty() ? say("networks.by_carrier", kind)
                    : network.locked() ? say("networks.locked", kind) : say("networks.open", kind),
                    network.carriers().equals("sim_new") ? Theme.WARN : Theme.MUTED);
            row.id("network-" + network.ssid());
            body.child(row);
        }
        if (view.networks().isEmpty()) {
            body.child(empty(Icon.WIFI, say("networks.none"), say("setup.no_signal")));
        }
        var open = line();
        var label = Containers.verticalFlow(Sizing.expand(), Sizing.content());
        label.child(words(say("networks.join_open"), Theme.TEXT));
        open.child(label);
        var toggle = new Toggle(view.openNetworks(), ACCENT, on -> send(new PhoneAction.OpenNetworks(on)));
        toggle.id("join-open");
        toggle.tooltip(say("networks.join_open.tip"));
        open.child(toggle);
        body.child(open);
    }

    private PhoneView.KnownRow knownRow(int id) {
        return view.known().stream().filter(k -> k.id() == id).findFirst().orElse(null);
    }

    /** A saved password which stopped working is typed again. */
    private void joinKnown(PhoneView.KnownRow entry) {
        var network = view.networks().stream().filter(n -> n.known() == entry.id()).findFirst().orElse(null);
        if (network == null) networkSheet(entry);
        else if (network.locked()) go("join", network.ref() + "\n" + network.ssid());
        else send(new PhoneAction.Join(network.ref(), network.ssid(), ""));
    }

    private void networkSheet(PhoneView.KnownRow entry) {
        sheet(box -> {
            box.child(words(lit(entry.ssid()), Theme.TEXT));
            if (entry.password()) box.child(words(say("networks.has_password"), Theme.MUTED));
            box.child(button("auto", say(entry.auto() ? "networks.auto.off" : "networks.auto.on"), null,
                    Btn.Style.NORMAL, () -> {
                        closeSheet();
                        send(new PhoneAction.AutoConnect(entry.id(), !entry.auto()));
                    }));
            box.child(button("forget", say("networks.forget"), null, Btn.Style.DANGER, () -> {
                closeSheet();
                send(new PhoneAction.ForgetNetwork(entry.id()), null,
                        () -> send(new PhoneAction.RestoreNetwork()));
            }));
            box.child(button("sheet-no", Theme.t("cancel"), null, Btn.Style.NORMAL, this::closeSheet));
        });
    }

    private void joinPage(FlowLayout body, String network) {
        var ssid = network.substring(network.indexOf('\n') + 1);
        body.child(words(say("join.explain", lit(ssid)), Theme.TEXT));
        var join = big("join", Parts.Art.of(Icon.WIFI), say("join.connect"), GREEN, () -> join(network));
        var problem = Txt.wrapped(lit(joinError), Theme.BAD);
        problem.id("join-error");
        var input = field(body, "key", say("field.password"), say("join.tip"), form, 64, null, v -> {
            join.enabled(!v.isEmpty());
            joinError = "";
            problem.text(Component.empty());
        });
        secrets.add("key");
        if (!showKey) masked(input);
        body.child(problem);
        body.child(button("show", Theme.t(showKey ? "hide" : "show"), Icon.EYE, Btn.Style.GHOST, () -> {
            showKey = !showKey;
            rebuildBody();
        }));
        join.enabled(!form.getOrDefault("key", "").isEmpty());
        pin(join);
    }

    private void join(String network) {
        var parts = network.split("\n", 2);
        var key = form.getOrDefault("key", "");
        if (key.isEmpty()) return;
        sendOrElse(new PhoneAction.Join(parts[0], parts[1], key), this::pop, refusal -> {
            if (refusal.endsWith(".denied")) {
                joinError = say("join.wrong").getString();
                rebuildBody();
            } else {
                toast(message(refusal), false, null);
            }
        });
    }

    /** What the password field says is wrong, or "". */
    public String joinProblem() {
        return joinError;
    }

    private void numberPage(FlowLayout body) {
        var card = card();
        if (view.number().isEmpty()) {
            card.child(words(say("number.none.long"), Theme.TEXT));
            card.child(words(say("number.exchange_help"), Theme.MUTED));
            body.child(card);
            pin(big("get-number", null, say("setup.get"), GREEN, () -> go("getnumber")));
            pin(button("manual", say("number.manual"), Icon.PENCIL, Btn.Style.NORMAL, () -> go("manual")));
            return;
        }
        card.child(new Parts.Live(() -> lit(view.number()), () -> Theme.TEXT, 3));
        if (!view.domain().isEmpty()) card.child(words(lit(view.number() + "@" + view.domain()), Theme.MUTED).centred());
        card.child(words(say(view.registered() ? "number.registered" : view.address().isEmpty() ? "number.offline"
                : view.exchange().isEmpty() && view.domain().isEmpty() ? "number.direct" : "number.waiting"),
                view.registered() ? Theme.GOOD : Theme.WARN).centred());
        body.child(card);
        pin(button("manual", say("number.change"), Icon.PENCIL, Btn.Style.NORMAL, () -> go("manual")));
        pin(button("remove-number", say("number.remove"), Icon.TRASH, Btn.Style.DANGER,
                () -> confirm(say("number.remove.confirm"), say("number.remove"),
                        () -> send(new PhoneAction.RemoveNumber()))));
    }

    private void manualPage(FlowLayout body) {
        seed("number", view.number());
        seed("domain", view.domain());
        seed("exchange", view.exchange());
        seed("account", "");
        seed("password", "");
        body.child(words(say("number.manual.explain"), Theme.MUTED));
        var save = big("save", Parts.Art.of(Icon.CHECK), say("save"), GREEN, this::saveNumber);
        field(body, "number", say("field.number"), say("number.field.tip"), form, 32, say("number.hint"),
                v -> save.enabled(!v.isBlank()));
        field(body, "exchange", say("setup.exchange"), say("setup.exchange.tip"), form, 128, say("optional"), null);
        field(body, "domain", say("field.domain"), say("field.domain.tip"), form, 128, say("optional"), null);
        field(body, "account", say("field.account"), say("field.account.tip"), form, 32, say("optional"), null);
        secrets.add("password");
        masked(field(body, "password", say("field.password"), say("field.password.tip"), form, 128, say("optional"), null));
        save.enabled(!form.getOrDefault("number", "").isBlank());
        pin(save);
        pin(button("cancel", Theme.t("cancel"), null, Btn.Style.NORMAL, this::pressBack));
    }

    private void saveNumber() {
        send(new PhoneAction.SetNumber(form.getOrDefault("number", "").strip(), form.getOrDefault("domain", ""),
                form.getOrDefault("exchange", ""), form.getOrDefault("account", ""),
                form.getOrDefault("password", "")), this::pop, null);
    }

    private void settingsChange(int ringtone, boolean silent, int wallpaper) {
        send(new PhoneAction.Settings(ringtone, silent, wallpaper));
    }

    private void soundPage(FlowLayout body) {
        var row = line();
        var words = Containers.verticalFlow(Sizing.expand(), Sizing.content());
        words.child(Txt.line(say("sound.silent"), Theme.TEXT));
        row.child(words);
        var toggle = new Toggle(view.silent(), ACCENT,
                on -> settingsChange(view.ringtone(), on, view.wallpaper()));
        toggle.id("silent");
        toggle.tooltip(say("sound.silent.tip"));
        row.child(toggle);
        var card = card();
        card.child(row);
        body.child(card);
        body.child(Txt.line(say("sound.ringtone"), Theme.MUTED));
        for (int i = 0; i < 6; i++) {
            int tone = i;
            var choice = button("tone-" + i, say("sound.tone." + i), view.ringtone() == i ? Icon.CHECK : null,
                    Btn.Style.NORMAL, () -> {
                        preview(tone);
                        settingsChange(tone, view.silent(), view.wallpaper());
                    });
            choice.selected(view.ringtone() == i);
            body.child(choice);
        }
    }

    private static void preview(int tone) {
        var sound = switch (tone) {
            case 1 -> net.minecraft.sounds.SoundEvents.NOTE_BLOCK_CHIME;
            case 2 -> net.minecraft.sounds.SoundEvents.NOTE_BLOCK_FLUTE;
            case 3 -> net.minecraft.sounds.SoundEvents.NOTE_BLOCK_XYLOPHONE;
            case 4 -> net.minecraft.sounds.SoundEvents.NOTE_BLOCK_GUITAR;
            case 5 -> net.minecraft.sounds.SoundEvents.NOTE_BLOCK_PLING;
            default -> net.minecraft.sounds.SoundEvents.NOTE_BLOCK_BELL;
        };
        Minecraft.getInstance().getSoundManager().play(
                net.minecraft.client.resources.sounds.SimpleSoundInstance.forUI(sound.value(), 1.5f));
    }

    private static Component wallpaperName(int index) {
        return say("wallpaper." + Math.floorMod(index, Look.WALLPAPERS.length));
    }

    private void wallpaperPage(FlowLayout body) {
        for (int i = 0; i < 8; i += 4) {
            var row = line();
            for (int k = i; k < i + 4; k++) {
                int choice = k;
                var swatch = new Parts.Swatch(k, view.wallpaper() == k,
                        () -> settingsChange(view.ringtone(), view.silent(), choice));
                swatch.id("wall-" + k);
                swatch.tooltip(wallpaperName(k));
                row.child(swatch);
            }
            body.child(row);
        }
        body.child(words(wallpaperName(view.wallpaper()), Theme.TEXT).centred());
    }

    /** Facts about this phone as it is now; nothing here is a remembered or a made-up value. */
    private void aboutPage(FlowLayout body) {
        var phone = card();
        fact(phone, "number", view.number().isEmpty() ? say("about.none") : lit(view.number()));
        fact(phone, "exchange", view.exchange().isEmpty() ? say("about.none") : lit(view.exchange()));
        fact(phone, "registered", say(view.number().isEmpty() ? "about.none"
                : view.registered() ? "about.registered.yes" : "about.registered.no"));
        body.child(phone);
        var network = card();
        fact(network, "network", view.signal() == 0 ? say("status.no_signal")
                : lit(view.network()).copy().append(" - ").append(say(view.kind().equals("tower") ? "networks.tower" : "networks.ap")));
        fact(network, "address", view.address().isEmpty() ? say("about.none") : lit(view.address()));
        fact(network, "signal", say("about.bars", view.signal()));
        body.child(network);
        var stored = card();
        fact(stored, "contacts", say("about.of", view.contacts().size(), PhoneData.MAX_CONTACTS));
        fact(stored, "messages", say("about.of", view.prefs().stored(), PhoneData.MAX_MESSAGES));
        fact(stored, "recents", say("about.of", view.recents().size(), PhoneData.MAX_RECENTS));
        fact(stored, "bookmarks", say("about.of", view.bookmarks().size(), PhoneData.MAX_BOOKMARKS));
        stored.child(words(say("about.oldest"), Theme.MUTED));
        body.child(stored);
        var owner = card();
        owner.child(words(say("about.text"), Theme.TEXT));
        owner.child(words(say("about.id", lit(view.phone().substring(0, 8))), Theme.MUTED));
        body.child(owner);
    }

    private static void fact(FlowLayout card, String name, Component value) {
        var out = Containers.verticalFlow(Sizing.fill(100), Sizing.content());
        out.child(words(say("about." + name), Theme.MUTED));
        var shown = words(value, Theme.TEXT);
        shown.id("about-" + name);
        out.child(shown);
        card.child(out);
    }

    @Override
    CustomPacketPayload packet(int seq, PhoneAction action) {
        return new PhonePackets.Act(view.phone(), seq, action);
    }

    /** A click on one of the pages; its answer is a result like any other. {@code done} runs if it was yes. */
    void pageAct(PageAction action, Runnable done) {
        request(number -> new PhonePagePackets.Act(view.phone(), number, action), done, null, null);
    }

    /** For what the screen asks by itself: a refusal is not told as if the player had tapped something. */
    void quietPageAct(PageAction action) {
        request(number -> new PhonePagePackets.Act(view.phone(), number, action), null, null, key -> {
        });
    }

    /** Like {@code seed}, and follows the server's value for as long as the player has not typed over it. */
    void reseed(String key, String value) {
        if (java.util.Objects.equals(form.get(key), initial.get(key))) {
            form.put(key, value);
            initial.put(key, value);
        }
    }

    /** What was typed under {@code key} is saved now, so leaving the page asks nothing. */
    void saved(String key, String value) {
        initial.put(key, value);
    }

    /** Asks once before something is added or allowed; nothing is destroyed, so the key is not red. */
    void confirmNeutral(Component text, Component yes, Runnable action) {
        sheet(box -> {
            box.child(words(text, Theme.TEXT));
            box.child(button("sheet-yes", yes, null, Btn.Style.PRIMARY, () -> {
                closeSheet();
                action.run();
            }));
            box.child(button("sheet-no", Theme.t("cancel"), null, Btn.Style.NORMAL, this::closeSheet));
        });
    }

    /** A box whose contents are never kept while the phone is away. */
    void secret(String id) {
        secrets.add(id);
    }

    @Override
    public void tick() {
        super.tick();
    }

    @Override
    public void removed() {
        keep();
        super.removed();
        if (ClientPlatform.get().canSend(PhonePackets.Act.TYPE)) {
            ClientPlatform.get().send(new PhonePackets.Act(view.phone(), 0, new PhoneAction.Close()));
        }
    }
}
