package dev.trunkline.client.phone;

import dev.trunkline.client.ui.Btn;
import dev.trunkline.client.ui.Pager;
import dev.trunkline.client.ui.Icon;
import dev.trunkline.client.ui.TextInput;
import dev.trunkline.client.ui.Theme;
import dev.trunkline.client.ui.Txt;
import dev.trunkline.client.ui.Ui;
import dev.trunkline.client.ui.Widget;
import dev.trunkline.mod.gui.phone.CallViews;
import dev.trunkline.mod.gui.phone.PhoneAction;
import dev.trunkline.mod.gui.phone.PhonePackets;
import dev.trunkline.mod.gui.phone.PhoneView;
import io.wispforest.owo.ui.base.BaseOwoScreen;
import io.wispforest.owo.ui.container.Containers;
import io.wispforest.owo.ui.container.FlowLayout;
import io.wispforest.owo.ui.container.ScrollContainer;
import io.wispforest.owo.ui.core.Color;
import io.wispforest.owo.ui.core.HorizontalAlignment;
import io.wispforest.owo.ui.core.Insets;
import io.wispforest.owo.ui.core.OwoUIAdapter;
import io.wispforest.owo.ui.core.ParentComponent;
import io.wispforest.owo.ui.core.Positioning;
import io.wispforest.owo.ui.core.Size;
import io.wispforest.owo.ui.core.Sizing;
import io.wispforest.owo.ui.core.Surface;
import io.wispforest.owo.ui.core.VerticalAlignment;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import org.lwjgl.glfw.GLFW;

/**
 * The frame both phones share: title bar, one scrolling page with a fixed footer, sheets for help and
 * confirmation, toasts, keyboard handling, and the call, keypad and recents views. A page is rebuilt only when
 * what it shows changes, keeping scroll position, focus and typed text.
 */
public abstract class PhoneShell extends BaseOwoScreen<FlowLayout> {
    static final int[][] WALLPAPERS = Look.WALLPAPERS;
    static final int ACCENT = 0xFF5AA9F0;
    static final int GREEN = 0xFF2FA866;
    static final int RED = 0xFFD9505C;

    static Component say(String key, Object... args) {
        return Component.translatable("gui.trunkline.cell." + key, args);
    }

    static Component lit(String text) {
        return Component.literal(text);
    }

    private record Pending(Runnable done, Runnable undo, Consumer<String> failed) {
    }

    private record Toast(Component text, boolean ok, Runnable undo, int[] ticks) {
    }

    private FlowLayout header;
    private FlowLayout subheader;
    private FlowLayout body;
    private FlowLayout footer;
    /** The page's main actions: fixed below the scrolling content, above the footer. */
    private FlowLayout actions;
    private Scroller scroll;
    private FlowLayout sheet;
    private FlowLayout toastLayer;
    private Toast toast;
    private FlowLayout screenColumn;
    /** How many times larger than the rest of the game's screens the phone is drawn. */
    private float zoom = 1;
    private int[] tooltipBox;
    private Size builtFor;
    private Object shownKey;
    private Object shownPage;
    private final Map<Integer, Pending> pending = new HashMap<>();
    /** Shared by all screens, so that a late answer is never taken for another screen's request. */
    private static int seq;
    int bodyWidth;
    int screenHeight;

    PhoneShell(Component title) {
        super(title);
    }

    // ---- what a phone provides ----

    /** Width and height the device wants to be when there is room. */
    abstract Size nominalSize();

    /** Width and height of the whole device for a window of this size. */
    abstract Size deviceSize();

    /** Builds the frame into {@code root} and returns the column which is the device's screen. */
    abstract FlowLayout frame(FlowLayout root, int width, int height);

    /** Which page is on screen; a change builds title bar, body and footer anew. */
    abstract Object page();

    /** A different page is about to be built. */
    void entered() {
    }

    /** What the body shows; a change rebuilds the body in place. */
    abstract Object bodyKey();

    abstract void buildHeader(FlowLayout header);

    abstract void buildBody(FlowLayout body);

    /** A second row under the title bar; empty on most pages. */
    void buildSubheader(FlowLayout subheader) {
    }

    abstract void buildFooter(FlowLayout footer);

    /** Three sentences about the page on screen. */
    abstract Component help();

    /** A different page has been built. */
    void navigated() {
    }

    /** Back one page; false if there is nowhere to go, so that the screen closes. */
    abstract boolean goBack();

    /** Enter in a text box. */
    void submit(String focused) {
    }

    abstract CustomPacketPayload packet(int seq, PhoneAction action);

    /** The page's scrolling area, which can say and be told how far down it is. */
    private static final class Scroller extends ScrollContainer<FlowLayout> {
        Scroller(FlowLayout body) {
            super(ScrollDirection.VERTICAL, Sizing.fill(100), Sizing.expand(), body);
        }

        double offset() {
            return scrollOffset;
        }

        int end() {
            return maxScroll;
        }

        void jump(double to) {
            scrollOffset = Math.min(to, maxScroll);
            currentScrollPosition = scrollOffset;
        }
    }

    double scrolled() {
        return scroll == null ? 0 : scroll.offset();
    }

    boolean scrolledToEnd() {
        return scroll != null && scroll.offset() >= scroll.end() - 1;
    }

    /** Goes back to a saved position; false while the page is still too short for it. */
    boolean scrollBack(double to) {
        if (scroll == null) return false;
        scroll.jump(to);
        return to <= scroll.end();
    }

    // ---- layout ----

    @Override
    protected OwoUIAdapter<FlowLayout> createAdapter() {
        // The root draws no tips for its children: see tooltip() below.
        return OwoUIAdapter.create(this, (width, height) -> new FlowLayout(width, height, FlowLayout.Algorithm.VERTICAL) {
            @Override
            public void drawTooltip(io.wispforest.owo.ui.core.OwoUIDrawContext context, int mouseX, int mouseY,
                    float partialTicks, float delta) {
            }
        });
    }

    @Override
    protected void build(FlowLayout root) {
        builtFor = Size.of(width, height);
        root.surface(Surface.flat(0x70000000));
        root.horizontalAlignment(HorizontalAlignment.CENTER);
        root.verticalAlignment(VerticalAlignment.CENTER);
        var size = deviceSize();
        var screen = frame(root, size.width(), size.height());
        screenColumn = screen;
        header = Containers.horizontalFlow(Sizing.fill(100), Sizing.fixed(18));
        header.gap(2);
        header.verticalAlignment(VerticalAlignment.CENTER);
        header.padding(Insets.horizontal(2));
        header.surface(Surface.flat(0x66000000));
        screen.child(header);
        subheader = Ui.column();
        subheader.gap(0);
        screen.child(subheader);
        body = Containers.verticalFlow(Sizing.fill(100), Sizing.content());
        body.gap(3);
        body.padding(Insets.of(3, 3, 4, 5));
        scroll = new Scroller(body);
        scroll.scrollbar(ScrollContainer.Scrollbar.flat(Color.ofArgb(0xFF7A869C)));
        scroll.scrollbarThiccness(2);
        scroll.id("body");
        screen.child(scroll);
        actions = Ui.column();
        actions.gap(2);
        screen.child(actions);
        footer = Ui.column();
        footer.gap(3);
        screen.child(footer);
        footerRow(screen);
        sheet = null;
        toastLayer = null;
        shownPage = null;
        navigate();
    }

    /** The home bar of a cellphone; a desk phone has none. */
    void footerRow(FlowLayout screen) {
    }

    /** Builds the page named by {@link #page()} if it is not the one shown, else refreshes it. */
    void navigate() {
        if (uiAdapter == null) return;
        var next = page();
        if (Objects.equals(next, shownPage)) {
            refresh();
            return;
        }
        closeSheet();
        // While the screen is first being built there is no focus yet, and nothing laid out to scroll.
        var focus = uiAdapter.rootComponent.focusHandler();
        if (focus != null) focus.focus(null, null);
        shownPage = next;
        turned = 0;
        entered();
        shownKey = bodyKey();
        header.configure((FlowLayout h) -> {
            h.clearChildren();
            buildHeader(h);
        });
        rebuildSubheader();
        footer.configure((FlowLayout f) -> {
            f.clearChildren();
            f.padding(Insets.none());
            buildFooter(f);
            if (!f.children().isEmpty()) f.padding(Insets.of(2, 3, 4, 4));
        });
        fillBody();
        if (focus != null && !body.children().isEmpty()) scroll.scrollTo(body.children().getFirst());
        navigated();
    }

    void rebuildHeader() {
        header.configure((FlowLayout h) -> {
            h.clearChildren();
            buildHeader(h);
        });
    }

    void rebuildSubheader() {
        subheader.configure((FlowLayout s) -> {
            s.clearChildren();
            s.padding(Insets.none());
            s.surface(Surface.BLANK);
            buildSubheader(s);
            // A page which painted the row itself keeps it edge to edge.
            if (!s.children().isEmpty() && s.surface() == Surface.BLANK) {
                s.padding(Insets.of(2, 2, 4, 4));
                s.surface(Surface.flat(0x66000000));
            }
        });
    }

    /** Rebuilds the body if what it shows has changed, without moving the player. */
    void refresh() {
        if (uiAdapter == null) return;
        var key = bodyKey();
        if (Objects.equals(key, shownKey)) return;
        shownKey = key;
        rebuildBody();
    }

    void rebuildBody() {
        var handler = uiAdapter.rootComponent.focusHandler();
        var focused = handler.focused();
        var id = focused == null ? null : focused.id();
        var source = handler.lastFocusSource();
        int cursor = focused instanceof io.wispforest.owo.ui.component.TextBoxComponent box
                ? box.getCursorPosition() : -1;
        fillBody();
        if (focused != null && focused.root() != uiAdapter.rootComponent && id != null) {
            var again = find(id);
            handler.focus(again, source);
            if (cursor >= 0 && again instanceof io.wispforest.owo.ui.component.TextBoxComponent box) {
                box.moveCursorTo(cursor, false);
            }
        }
    }

    private void fillBody() {
        filling = null;
        actions.configure((FlowLayout a) -> {
            a.clearChildren();
            a.padding(Insets.none());
            body.configure((FlowLayout b) -> {
                b.clearChildren();
                buildBody(b);
            });
            if (!a.children().isEmpty()) a.padding(Insets.of(2, 3, 4, 4));
        });
        // Only now is it known how much room the fixed buttons leave.
        if (filling != null) {
            int room = scroll.height() - body.padding().get().vertical();
            if (room > filling.height()) filling.verticalSizing(Sizing.fixed(room));
        }
        if (paged()) paginate();
        placeToast();
    }

    /** Whether a page which does not fit turns pages instead of scrolling. */
    boolean paged() {
        return false;
    }

    private int turned;

    /**
     * Keeps as many of the body's blocks, in order, as there is room for, and puts "Previous, Next" above the
     * fixed buttons for the rest.
     */
    private void paginate() {
        var all = List.copyOf(body.children());
        int gap = body.gap();
        int total = -gap;
        for (var child : all) total += child.fullSize().height() + gap;
        // Nothing is laid out yet while the screen is first built; init() does the page again.
        if (scroll.height() <= 0 || all.isEmpty()
                || total <= scroll.height() - body.padding().get().vertical()) return;
        var holder = Ui.column();
        holder.child(Pager.row("turn", 0, 2, ACCENT, to -> { }));
        actions.configure((FlowLayout a) -> {
            a.child(0, holder);
            a.padding(Insets.of(2, 3, 4, 4));
        });
        int room = scroll.height() - body.padding().get().vertical();
        var pages = new java.util.ArrayList<List<io.wispforest.owo.ui.core.Component>>();
        int used = 0;
        for (var child : all) {
            int tall = child.fullSize().height();
            if (pages.isEmpty() || used + gap + tall > room) {
                pages.add(new java.util.ArrayList<>());
                used = tall;
            } else {
                used += gap + tall;
            }
            pages.getLast().add(child);
        }
        // One block too tall on its own: nothing to turn to.
        if (pages.size() < 2) {
            actions.configure((FlowLayout a) -> a.removeChild(holder));
            return;
        }
        turned = Math.clamp(turned, 0, pages.size() - 1);
        holder.configure((FlowLayout h) -> {
            h.clearChildren();
            h.child(Pager.row("turn", turned, pages.size(), ACCENT, to -> {
                turned = to;
                rebuildBody();
            }));
        });
        body.configure((FlowLayout b) -> {
            b.clearChildren();
            for (var child : pages.get(turned)) b.child(child);
        });
    }

    /**
     * Puts a main action of the page (Accept, Pay, Send, Save, Delete and the like) in the fixed footer, where the
     * content scrolling above can never push it away. Only while the body is being built.
     */
    void pin(io.wispforest.owo.ui.core.Component action) {
        actions.child(action);
    }

    /** Why it did not work: right above the fixed buttons, where no scrolling can hide it. */
    Txt alert(Component why) {
        var out = words(why, Theme.BAD).atMost(4);
        pin(out);
        return out;
    }

    /** Scrolls to the newest entry, for conversations. */
    void scrollToEnd() {
        if (scroll != null && !body.children().isEmpty()) scroll.scrollTo(body.children().getLast());
    }

    public io.wispforest.owo.ui.core.Component find(String id) {
        return uiAdapter == null ? null
                : uiAdapter.rootComponent.childById(io.wispforest.owo.ui.core.Component.class, id);
    }

    FlowLayout screenColumn() {
        return screenColumn;
    }

    /** Where the title bar ends; banners stay above this, clear of every input and action. */
    int headerBottom() {
        return header == null ? 0 : header.y() + header.height();
    }

    private FlowLayout filling;

    /** Adds a block which takes the whole free height of the page, with its contents in the middle of it. */
    void fillPage(FlowLayout body, FlowLayout block) {
        block.horizontalAlignment(HorizontalAlignment.CENTER);
        block.verticalAlignment(VerticalAlignment.CENTER);
        body.child(block);
        filling = block;
    }

    /** How somebody who is not a contact is shown. */
    String shown(String peer) {
        return peer;
    }

    public FlowLayout rootComponent() {
        return uiAdapter.rootComponent;
    }

    // ---- pieces ----

    /** A title with the "?" tip, an optional back arrow before it and buttons after it. */
    void title(FlowLayout header, Component text, boolean back, io.wispforest.owo.ui.core.Component... actions) {
        if (back) {
            var arrow = new Parts.Mini(Parts.Art.of(Icon.BACK), say("back.tip"), this::pressBack);
            arrow.id("back");
            header.child(arrow);
        }
        var words = Containers.verticalFlow(Sizing.expand(), Sizing.content());
        words.padding(Insets.left(back ? 1 : 3));
        var label = Txt.line(text, Theme.TEXT);
        label.horizontalSizing(Sizing.fill(100));
        words.child(label);
        header.child(words);
        for (var action : actions) header.child(action);
        var help = new Parts.Mini(Parts.Art.of(Icon.HELP), say("help.tip"), () -> Theme.MUTED, () -> note(help()));
        help.id("help");
        header.child(help);
    }

    Parts.Mini mini(String id, Parts.Art art, Component tooltip, Runnable action) {
        var out = new Parts.Mini(art, tooltip, action);
        out.id(id);
        return out;
    }

    Parts.Big big(String id, Parts.Art art, Component label, int colour, Runnable action) {
        var out = new Parts.Big(art, label, colour, action);
        out.id(id);
        return out;
    }

    Btn button(String id, Component label, Icon icon, Btn.Style style, Runnable action) {
        var out = Ui.button(id, label, icon, style, ACCENT, action);
        out.horizontalSizing(Sizing.fill(100));
        return out;
    }

    static Txt words(Component text, int colour) {
        return Txt.wrapped(text, colour);
    }

    static FlowLayout card() {
        var out = Containers.verticalFlow(Sizing.fill(100), Sizing.content());
        out.gap(3);
        out.padding(Insets.of(5));
        out.surface(Theme.panel(0xE0202835));
        return out;
    }

    static FlowLayout line() {
        var out = Containers.horizontalFlow(Sizing.fill(100), Sizing.content());
        out.gap(3);
        out.verticalAlignment(VerticalAlignment.CENTER);
        return out;
    }

    /**
     * One of {@code of} equal columns. The library rounds each share on its own, which can make two halves of an
     * odd width one pixel too wide; so the share is taken of a width which divides.
     */
    private static final class Share extends FlowLayout {
        private final int of;

        Share(int of) {
            super(Sizing.expand(100 / of), Sizing.content(), FlowLayout.Algorithm.VERTICAL);
            this.of = of;
        }

        @Override
        public void inflate(io.wispforest.owo.ui.core.Size space) {
            super.inflate(io.wispforest.owo.ui.core.Size.of(space.width() / of * of, space.height()));
        }
    }

    /** Equal columns side by side. */
    static FlowLayout columns(io.wispforest.owo.ui.core.Component... parts) {
        var out = line();
        for (var part : parts) {
            var holder = new Share(parts.length);
            holder.child(part);
            out.child(holder);
        }
        return out;
    }

    /** A labelled text box with an example in its tooltip; the value lives in {@code model}. */
    TextInput field(FlowLayout into, String id, Component label, Component tooltip, Map<String, String> model,
            int max, Component hint, Consumer<String> changed) {
        var input = new TextInput(id, model.getOrDefault(id, ""), max, hint, value -> {
            model.put(id, value);
            if (changed != null) changed.accept(value);
        });
        input.box().id(id + "-box");
        if (tooltip != null) input.box().tooltip(Widget.tip(tooltip));
        if (label != null) {
            var name = Txt.line(label, Theme.MUTED);
            name.horizontalSizing(Sizing.fill(100));
            if (tooltip != null) name.tooltip(Widget.tip(tooltip));
            into.child(name);
        }
        into.child(input.component());
        return input;
    }

    static void masked(TextInput input) {
        input.box().setFormatter((text, at) -> net.minecraft.util.FormattedCharSequence
                .forward("*".repeat(text.length()), net.minecraft.network.chat.Style.EMPTY));
    }

    static FlowLayout empty(Icon icon, Component title, Component help) {
        var out = Ui.emptyState(icon, title, help, null);
        out.surface(Theme.panel(0xE0202835));
        return out;
    }

    // ---- call, keypad and recents, the same on both phones ----

    static boolean ringingIn(PhoneView.CallRow call) {
        return call.state().equals("ringing_in");
    }

    static boolean ongoing(PhoneView.CallRow call) {
        return call.present() && !call.state().equals("ended") && !call.state().equals("busy")
                && !call.state().equals("idle");
    }

    static String clock(int seconds) {
        return String.format("%d:%02d", seconds / 60, seconds % 60);
    }

    private long callAt;
    final CallPages callPages = new CallPages(this);

    /** To be called when a new view arrives, so that the call timer runs smoothly between updates. */
    void seen(PhoneView.CallRow call) {
        if (call.state().equals("active")) callAt = System.currentTimeMillis() - call.seconds() * 1000L;
    }

    int callSeconds() {
        return (int) Math.max(0, (System.currentTimeMillis() - callAt) / 1000);
    }

    /** The full-screen incoming, outgoing and in-call views. */
    void callBody(FlowLayout body, PhoneView.CallRow call, String name, CallViews.CallsRow calls) {
        callPages.build(body, call, name, calls);
    }

    /** Somebody the call page offers to transfer to or to add. */
    record Pick(String name, String number) {
    }

    List<Pick> pickList() {
        return List.of();
    }

    /** Shows the keypad while a call stays on. */
    void openKeypad() {
    }

    /** Whether this phone has Messages. */
    boolean canText() {
        return false;
    }

    void text(String peer) {
    }

    /** The key which opens Simple Voice Chat's own screen, as the player has it bound. */
    static Component voiceKey() {
        for (var key : Minecraft.getInstance().options.keyMappings) {
            if (key.getName().equals("key.voice_chat")) return key.getTranslatedKeyMessage();
        }
        return lit("V");
    }

    static Component reason(String code) {
        var key = "gui.trunkline.cell.reason." + code;
        return net.minecraft.client.resources.language.I18n.exists(key) ? Component.translatable(key)
                : say("reason.other", code.replace('_', ' '));
    }

    private static final String[][] KEYS = { { "1", "" }, { "2", "ABC" }, { "3", "DEF" }, { "4", "GHI" },
            { "5", "JKL" }, { "6", "MNO" }, { "7", "PQRS" }, { "8", "TUV" }, { "9", "WXYZ" }, { "*", "" },
            { "0", "+" }, { "#", "" } };

    /** The number line (which can also be typed into), twelve keys and the green button. */
    void keypad(FlowLayout into, Map<String, String> model) {
        keypad(into, model, null);
    }

    /** {@code beside} is a second main button, which shares the line with "Call". */
    void keypad(FlowLayout into, Map<String, String> model, Parts.Big beside) {
        var row = line();
        var holder = Containers.verticalFlow(Sizing.expand(), Sizing.content());
        var input = field(holder, "number", null, say("dial.tip"), model, 128, say("dial.hint"), null);
        row.child(holder);
        row.child(mini("erase", Parts.Art.of(PixelIcons.ERASE), say("dial.erase"), () -> {
            var value = input.value();
            if (!value.isEmpty()) input.box().setValue(value.substring(0, value.length() - 1));
        }));
        into.child(row);
        for (int i = 0; i < KEYS.length; i += 3) {
            var keys = line();
            keys.gap(2);
            for (int k = i; k < i + 3; k++) {
                var digit = KEYS[k][0];
                var key = new Parts.Key(digit, KEYS[k][1], () -> input.box().setValue(input.value() + digit));
                key.id("key-" + digit);
                keys.child(key);
            }
            into.child(keys);
        }
        var call = big("call", Parts.Art.of(Icon.PHONE), say("dial.call"), GREEN, () -> dial(model));
        pin(beside == null ? call : columns(beside, call));
    }

    /** "Redial" for the newest call made, under the keypad. */
    void redial(FlowLayout into, List<PhoneView.RecentRow> recents) {
        recents.stream().filter(PhoneView.RecentRow::outgoing).findFirst().ifPresent(last -> into.child(
                button("redial", say("dial.redial", lit(shown(last.peer()))), Icon.PHONE, Btn.Style.NORMAL,
                        () -> send(new PhoneAction.Dial(last.peer())))));
    }

    void dial(Map<String, String> model) {
        var number = model.getOrDefault("number", "").strip();
        if (number.isEmpty()) toast(say("dial.empty"), false, null);
        else send(new PhoneAction.Dial(number));
    }

    private static final java.time.format.DateTimeFormatter CLOCK = pattern("HH:mm"),
            DAY = pattern("EEEE d MMMM"), SHORT_DAY = pattern("d MMM");

    private static java.time.format.DateTimeFormatter pattern(String pattern) {
        return java.time.format.DateTimeFormatter.ofPattern(pattern, java.util.Locale.ENGLISH);
    }

    private static String format(java.time.Instant at, java.time.format.DateTimeFormatter as) {
        return as.format(at.atZone(java.time.ZoneId.systemDefault()));
    }

    /** The one clock of both phones: status bar, home screen, messages and recent calls all read like this. */
    static String timeNow() {
        return format(java.time.Instant.now(), CLOCK);
    }

    static String dateNow() {
        return format(java.time.Instant.now(), DAY);
    }

    static Component when(long epochSeconds) {
        var zone = java.time.ZoneId.systemDefault();
        var at = java.time.Instant.ofEpochSecond(epochSeconds);
        var today = at.atZone(zone).toLocalDate().equals(java.time.LocalDate.now(zone));
        return lit(format(at, today ? CLOCK : SHORT_DAY));
    }

    /** Who a recent call was with, marked as proved or as only claimed. */
    Component caller(PhoneView.RecentRow recent) {
        var who = lit(recent.name().isEmpty() ? shown(recent.peer()) : recent.name());
        if (recent.outgoing()) return who;
        if (recent.verified()) return say("caller.verified", who);
        return recent.name().isEmpty() ? who : say("caller.claims", lit(recent.peer()));
    }

    Parts.Row recentRow(PhoneView.RecentRow recent, Runnable action) {
        var missed = !recent.outgoing() && !recent.answered();
        var claimed = !recent.outgoing() && !recent.verified();
        // A row is one line: the number, with "Unverified" under it.
        var out = new Parts.Row(claimed ? lit(shown(recent.peer())) : caller(recent), action);
        out.initial(claimed ? "" : recent.name());
        Component what = missed ? say("recent.missed") : recent.outgoing()
                ? say(recent.answered() ? "recent.out" : "recent.unanswered", clock(recent.seconds()))
                : say("recent.in", clock(recent.seconds()));
        // A call of ours which got nowhere says why: "Number not found" is not "no answer".
        if (recent.outgoing() && !recent.answered()
                && java.util.List.of("not_found", "busy", "declined", "unavailable", "restricted", "network", "timeout")
                        .contains(recent.reason())) {
            what = say("reason." + recent.reason());
        }
        out.subtitle(claimed ? say("recent.unverified", what) : what,
                missed ? Theme.BAD : Theme.MUTED);
        out.side(when(recent.at()));
        out.id("recent-" + recent.id());
        return out;
    }

    // ---- actions and answers ----

    void send(PhoneAction action) {
        send(action, null, null);
    }

    /** {@code done} runs when the server agrees; {@code undo} is then offered for a few seconds. */
    void send(PhoneAction action, Runnable done, Runnable undo) {
        request(number -> packet(number, action), done, undo, null);
    }

    /** {@code failed} takes the refusal's key instead of a toast, to show it beside what was wrong. */
    void sendOrElse(PhoneAction action, Runnable done, Consumer<String> failed) {
        request(number -> packet(number, action), done, null, failed);
    }

    /** Sends any packet whose answer is a {@link PhonePackets.Result} carrying the number given to it. */
    void request(java.util.function.IntFunction<CustomPacketPayload> packet, Runnable done, Runnable undo,
            Consumer<String> failed) {
        int number = ++seq;
        pending.put(number, new Pending(done, undo, failed));
        dev.trunkline.platform.ClientPlatform.get().send(packet.apply(number));
    }

    void answer(PhonePackets.Result result) {
        if (result.close()) {
            Minecraft.getInstance().setScreen(null);
            var player = Minecraft.getInstance().player;
            if (player != null) player.displayClientMessage(message(result.key()), true);
            return;
        }
        var waiting = pending.remove(result.seq());
        if (result.ok()) {
            if (waiting != null && waiting.done() != null) waiting.done().run();
            if (!result.key().isEmpty()) toast(message(result.key()), true, waiting == null ? null : waiting.undo());
        } else if (waiting != null && waiting.failed() != null) {
            waiting.failed().accept(result.key());
        } else {
            toast(message(result.key()), false, null);
        }
    }

    static Component message(String key) {
        if (net.minecraft.client.resources.language.I18n.exists(key)) return Component.translatable(key);
        return say("error.other", key.substring(key.lastIndexOf('.') + 1).replace('_', ' '));
    }

    // ---- sheets ----

    private static final class Layer extends FlowLayout {
        Layer() {
            super(Sizing.fill(100), Sizing.fill(100), FlowLayout.Algorithm.VERTICAL);
        }

        @Override
        public boolean onMouseDown(double mouseX, double mouseY, int button) {
            super.onMouseDown(mouseX, mouseY, button);
            return true;
        }

        @Override
        public boolean onMouseScroll(double mouseX, double mouseY, double amount) {
            super.onMouseScroll(mouseX, mouseY, amount);
            return true;
        }
    }

    /** A sheet over the screen; {@code fill} adds its contents. */
    void sheet(Consumer<FlowLayout> fill) {
        closeSheet();
        uiAdapter.rootComponent.focusHandler().focus(null, null);
        var layer = new Layer();
        layer.surface(Surface.flat(0xB0000000));
        layer.zIndex(200);
        layer.positioning(Positioning.absolute(0, 0));
        layer.horizontalAlignment(HorizontalAlignment.CENTER);
        layer.verticalAlignment(VerticalAlignment.CENTER);
        int w = deviceSize().width() - 20;
        var box = Containers.verticalFlow(Sizing.fixed(w), Sizing.content());
        box.gap(Theme.GAP);
        box.padding(Insets.of(Theme.PAD));
        box.surface(Theme.framed(0xFF1B212C, ACCENT));
        var content = Containers.verticalFlow(Sizing.fill(100), Sizing.content());
        content.gap(Theme.GAP);
        content.padding(Insets.right(4));
        fill.accept(content);
        content.inflate(Size.of(w - 2 * Theme.PAD, 2000));
        int room = Math.min(content.fullSize().height(), height - 40);
        var area = Containers.verticalScroll(Sizing.fill(100), Sizing.fixed(Math.max(16, room)), content);
        area.scrollbar(ScrollContainer.Scrollbar.flat(Color.ofArgb(0xFF7A869C)));
        box.child(area);
        layer.child(box);
        sheet = layer;
        uiAdapter.rootComponent.child(layer);
    }

    void closeSheet() {
        if (sheet != null) uiAdapter.rootComponent.removeChild(sheet);
        sheet = null;
    }

    public boolean sheetOpen() {
        return sheet != null;
    }

    /** A sheet with a few sentences and "Got it". */
    void note(Component text) {
        sheet(box -> {
            box.child(words(text, Theme.TEXT));
            box.child(button("sheet-ok", Theme.t("got_it"), null, Btn.Style.PRIMARY, this::closeSheet));
        });
    }

    /** Asks once before something is removed or thrown away. */
    void confirm(Component text, Component yes, Runnable action) {
        sheet(box -> {
            box.child(words(text, Theme.TEXT));
            box.child(button("sheet-yes", yes, null, Btn.Style.DANGER, () -> {
                closeSheet();
                action.run();
            }));
            box.child(button("sheet-no", Theme.t("cancel"), null, Btn.Style.NORMAL, this::closeSheet));
        });
    }

    // ---- toasts ----

    public void toast(Component text, boolean ok, Runnable undo) {
        toast = new Toast(text, ok, undo, new int[] { undo != null ? 160 : ok ? 50 : 100 });
        buildToast();
    }

    /** What the toast on screen says, or "". */
    public String toastText() {
        return toast == null ? "" : toast.text().getString();
    }

    /** A little narrower than the screen it lies on. */
    int toastWidth() {
        return deviceSize().width() - 18;
    }

    /** Whether a toast goes under the title instead of over the foot of the page. */
    boolean toastOnTop() {
        return false;
    }

    /**
     * A toast lies on the scrolling part of the page only: at its foot, just above the fixed buttons, or at its
     * head. So it never covers a button, a text box of the footer or the title.
     */
    private void placeToast() {
        if (toastLayer == null || scroll == null) return;
        int low = scroll.y() + scroll.height() - toastLayer.height() - 2;
        int y = toastOnTop() ? scroll.y() + 2 : Math.max(scroll.y() + 1, low);
        // A very short page: rather up over the title than down over the buttons.
        y = Math.min(y, Math.max(screenColumn.y(), low + 1));
        toastLayer.positioning(Positioning.absolute((screenColumn.width() - toastWidth()) / 2, y - screenColumn.y()));
    }

    private void buildToast() {
        if (toastLayer != null) screenColumn.removeChild(toastLayer);
        toastLayer = null;
        if (toast == null) return;
        var shown = toast;
        // A toast lies on the page: without an Undo button, what is under it can still be pressed.
        boolean passes = shown.undo() == null;
        toastLayer = new FlowLayout(Sizing.fixed(toastWidth()), Sizing.content(), FlowLayout.Algorithm.VERTICAL) {
            @Override
            public boolean isInBoundingBox(double x, double y) {
                return !passes && super.isInBoundingBox(x, y);
            }
        };
        toastLayer.zIndex(300);
        toastLayer.configure((FlowLayout layer) -> {
            layer.clearChildren();
            var row = line();
            row.padding(Insets.of(4, 4, 6, 4));
            row.surface(Theme.framed(0xFF0E1218, shown.ok() ? Theme.GOOD : Theme.BAD));
            var words = Containers.verticalFlow(Sizing.expand(), Sizing.content());
            words.child(Txt.wrapped(shown.text(), Theme.TEXT));
            row.child(words);
            if (shown.undo() != null) {
                row.child(Ui.button("toast-undo", Theme.t("undo"), null, Btn.Style.NORMAL, ACCENT, () -> {
                    toast = null;
                    buildToast();
                    shown.undo().run();
                }));
            }
            layer.child(row);
        });
        toastLayer.positioning(Positioning.absolute(0, 0));
        screenColumn.child(toastLayer);
        placeToast();
    }

    @Override
    public void tick() {
        super.tick();
        if (toast != null && --toast.ticks()[0] <= 0) {
            toast = null;
            if (uiAdapter != null) buildToast();
        }
    }

    // ---- resizing and keys ----

    @Override
    protected void init() {
        var window = Minecraft.getInstance().getWindow();
        zoom = fit(window);
        width = (int) (window.getGuiScaledWidth() / zoom + 0.001f);
        height = (int) (window.getGuiScaledHeight() / zoom + 0.001f);
        super.init();
        if (uiAdapter == null || builtFor == null) return;
        if (!builtFor.equals(Size.of(width, height))) {
            uiAdapter.rootComponent.configure((FlowLayout r) -> {
                r.clearChildren();
                build(r);
            });
            buildToast();
        }
        // Built before anything was laid out: only now is it known what fits on a page.
        if (paged()) rebuildBody();
    }

    /** The enlargement for this window: whole steps of the rest of the game's screens. */
    float fit(com.mojang.blaze3d.platform.Window window) {
        var wanted = nominalSize();
        return Math.max(1, Math.min(window.getGuiScaledWidth() / (wanted.width() + 8),
                window.getGuiScaledHeight() / (wanted.height() + 4)));
    }

    public float zoom() {
        return zoom;
    }

    /** Where the tip on screen was drawn, in the window's own units: x, y, width, height; or null. */
    public int[] tooltipBox() {
        return tooltipBox;
    }

    /**
     * The only place a phone draws tips. The game keeps them inside the whole window, which the enlarged or shrunk
     * phone knows nothing of, so they are drawn outside its scale, beside what the pointer is on: above it, or below
     * where there is no room above.
     */
    private void tooltip(net.minecraft.client.gui.GuiGraphics graphics, int mouseX, int mouseY) {
        tooltipBox = null;
        if (uiAdapter == null) return;
        io.wispforest.owo.ui.core.Component target =
                uiAdapter.rootComponent.childAt((int) (mouseX / zoom), (int) (mouseY / zoom));
        while (target != null && (target.tooltip() == null || target.tooltip().isEmpty())) target = target.parent();
        if (target == null) return;
        int left = (int) Math.floor(target.x() * zoom), top = (int) Math.floor(target.y() * zoom);
        int right = (int) Math.ceil((target.x() + target.width()) * zoom);
        int bottom = (int) Math.ceil((target.y() + target.height()) * zoom);
        net.minecraft.client.gui.screens.inventory.tooltip.ClientTooltipPositioner beside =
                (windowWidth, windowHeight, x, y, w, h) -> {
                    // The frame the game draws reaches 4 units past the text on every side.
                    int across = Math.clamp((left + right - w) / 2, 4, Math.max(4, windowWidth - w - 4));
                    int down = top - h - 5 >= 4 ? top - h - 5
                            : Math.min(bottom + 5, Math.max(4, windowHeight - h - 4));
                    tooltipBox = new int[] { across - 4, down - 4, w + 8, h + 8 };
                    return new org.joml.Vector2i(across, down);
                };
        ((io.wispforest.owo.mixin.ui.DrawContextInvoker) graphics).owo$renderTooltipFromComponents(
                Minecraft.getInstance().font, target.tooltip(), mouseX, mouseY, beside);
        graphics.flush();
    }

    // The screen is laid out in a smaller space and drawn enlarged; the pointer is mapped back into it.

    @Override
    public void render(net.minecraft.client.gui.GuiGraphics graphics, int mouseX, int mouseY, float delta) {
        var pose = graphics.pose();
        pose.pushPose();
        pose.scale(zoom, zoom, 1);
        super.render(graphics, (int) (mouseX / zoom), (int) (mouseY / zoom), delta);
        pose.popPose();
        tooltip(graphics, mouseX, mouseY);
    }

    @Override
    public boolean mouseClicked(double x, double y, int button) {
        return super.mouseClicked(x / zoom, y / zoom, button);
    }

    @Override
    public boolean mouseReleased(double x, double y, int button) {
        if (button == 0) Parts.Hold.released();
        return super.mouseReleased(x / zoom, y / zoom, button);
    }

    @Override
    public boolean mouseDragged(double x, double y, int button, double dx, double dy) {
        return super.mouseDragged(x / zoom, y / zoom, button, dx / zoom, dy / zoom);
    }

    @Override
    public boolean mouseScrolled(double x, double y, double across, double down) {
        return super.mouseScrolled(x / zoom, y / zoom, across, down);
    }

    @Override
    public void mouseMoved(double x, double y) {
        super.mouseMoved(x / zoom, y / zoom);
    }

    void pressBack() {
        if (sheet != null) closeSheet();
        else if (!goBack()) onClose();
    }

    ParentComponent topLayer() {
        return sheet != null ? sheet : uiAdapter.rootComponent;
    }

    private void cycle(boolean forwards) {
        var all = new ArrayList<io.wispforest.owo.ui.core.Component>();
        topLayer().collectDescendants(all);
        all.removeIf(c -> c instanceof ParentComponent
                || !c.canFocus(io.wispforest.owo.ui.core.Component.FocusSource.KEYBOARD_CYCLE));
        if (all.isEmpty()) return;
        var handler = uiAdapter.rootComponent.focusHandler();
        int at = all.indexOf(handler.focused());
        int next = at < 0 ? forwards ? 0 : all.size() - 1 : Math.floorMod(at + (forwards ? 1 : -1), all.size());
        var target = all.get(next);
        handler.focus(target, io.wispforest.owo.ui.core.Component.FocusSource.KEYBOARD_CYCLE);
        for (var parent = target.parent(); parent != null; parent = parent.parent()) {
            if (parent instanceof ScrollContainer<?> area) {
                if (target.y() < area.y() || target.y() + target.height() > area.y() + area.height()) {
                    area.scrollTo(target);
                }
                break;
            }
        }
    }

    @Override
    public boolean keyPressed(int key, int scan, int modifiers) {
        if (uiAdapter == null) return false;
        if (key == GLFW.GLFW_KEY_ESCAPE) {
            pressBack();
            return true;
        }
        if (key == GLFW.GLFW_KEY_TAB) {
            cycle((modifiers & GLFW.GLFW_MOD_SHIFT) == 0);
            return true;
        }
        var focused = uiAdapter.rootComponent.focusHandler().focused();
        if (focused == null) return false;
        if (focused instanceof Widget) return focused.onKeyPress(key, scan, modifiers);
        if ((key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER)
                && !(focused instanceof io.wispforest.owo.ui.component.TextAreaComponent)) {
            var id = focused.id();
            submit(id == null ? "" : id.replace("-box", ""));
            return true;
        }
        focused.onKeyPress(key, scan, modifiers);
        return true;
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
