package dev.trunkline.client.ui;

import io.wispforest.owo.ui.base.BaseOwoScreen;
import io.wispforest.owo.ui.component.TextBoxComponent;
import io.wispforest.owo.ui.container.Containers;
import io.wispforest.owo.ui.container.FlowLayout;
import io.wispforest.owo.ui.container.ScrollContainer;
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
import java.util.List;
import java.util.function.Consumer;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;

/**
 * The shell every device screen uses: header with status pill, sidebar (icons only when narrow), one page at a
 * time which scrolls, dialogs, dropdowns, help, and toasts at the bottom. Updates rebuild the page's contents in
 * place, keeping scroll position, focus and typed text.
 */
public abstract class KitScreen extends BaseOwoScreen<FlowLayout> {
    /** A page of the sidebar; {@code apart} draws a line above it, where another group of pages begins. */
    public record Nav(String id, Icon icon, Component label, boolean grouped) {
        public Nav(String id, Icon icon, Component label) {
            this(id, icon, label, false);
        }

        public Nav apart() {
            return new Nav(id, icon, label, true);
        }
    }

    private static final class Toast {
        final Component text;
        final boolean ok;
        final Runnable undo;
        int ticks;

        Toast(Component text, boolean ok, Runnable undo) {
            this.text = text;
            this.ok = ok;
            this.undo = undo;
            this.ticks = undo != null ? 160 : ok ? 60 : 120;
        }
    }

    protected final int accent;
    private String page;
    private int windowWidth;
    private int windowHeight;
    private boolean narrow;

    private FlowLayout header;
    private FlowLayout sidebar;
    /** The pages the sidebar was built with. */
    private List<String> listed = List.of();
    private FlowLayout toolbar;
    private FlowLayout body;
    private ScrollContainer<FlowLayout> scroll;
    private FlowLayout frame;

    private Dialog dialog;
    private Dialog behind;
    private FlowLayout dialogLayer;
    private FlowLayout popupLayer;
    private FlowLayout toastLayer;
    private final List<Toast> toasts = new ArrayList<>();
    private Size builtFor;
    private FactsPage facts;
    private dev.trunkline.mod.block.Lights lit;
    private long turnedAt;
    /** Which screenful of a long page shows. */
    private int screenful;
    /** What in the page's contents shows numbers which move all the time; run instead of a rebuild. */
    private final List<Runnable> live = new ArrayList<>();

    private static final long FADE_MILLIS = 120;

    protected KitScreen(Component title, int accent, String firstPage) {
        super(title);
        this.accent = accent;
        this.page = firstPage;
    }

    // ---- what a screen provides ----

    protected abstract List<Nav> nav();

    /** The device's name, the one plain sentence and the pill. */
    protected abstract Component heading();

    protected abstract Component sentence();

    /** The block this screen is about, whose light's reason takes the place of the sentence; or null. */
    protected net.minecraft.core.BlockPos device() {
        return null;
    }

    protected abstract Pill pill();

    /** The block whose Facts page this screen has, or null for none. */
    protected net.minecraft.core.BlockPos factsAt() {
        return device();
    }

    /** The page which gets the card for the device's name, or null if the screen has its own control for it. */
    protected String namePage() {
        return "settings";
    }

    private void nameCard(FlowLayout into, net.minecraft.core.BlockPos at) {
        var name = DeviceNote.name(at);
        nameCard(into, "device-name", name, () -> nameOfDevice(at, name));
    }

    /** The one card for a device's name, whichever way the screen renames: it goes first on its page. */
    protected void nameCard(FlowLayout into, String id, String name, Runnable change) {
        var card = Ui.card();
        var row = Ui.row();
        var words = Ui.stretch();
        words.child(Txt.line(Theme.t("device_name"), Theme.TEXT).horizontalSizing(Sizing.fill(100)));
        words.child(Txt.line(name.isEmpty() ? Theme.t("device_name.none") : Component.literal(name), Theme.MUTED)
                .horizontalSizing(Sizing.fill(100)));
        row.child(words);
        row.child(Ui.button(id, Theme.t("change"), Icon.PENCIL, Btn.Style.NORMAL, accent, change));
        card.child(row);
        into.child(card);
    }

    private void nameOfDevice(net.minecraft.core.BlockPos at, String current) {
        var value = new String[] { current };
        var dialog = new Dialog[1];
        dialog[0] = new Dialog(Theme.t("device_name"), Theme.t("save"), d -> d.text("name", Theme.t("field.name"),
                Theme.t("device_name.tip"), value[0], dev.trunkline.core.router.RouterState.MAX_NAME,
                v -> value[0] = v, () -> null),
                () -> {
                    DeviceNote.rename(at, value[0]);
                    closeDialog();
                }).model(() -> value[0]);
        open(dialog[0]);
    }

    private List<Nav> pages() {
        if (factsAt() == null) return nav();
        var out = new ArrayList<>(nav());
        var about = new Nav("facts", Icon.HELP, Theme.t("page.facts"));
        // A long menu is in groups; a short one needs no line for this.
        out.add(out.size() > 6 ? about.apart() : about);
        return out;
    }

    protected abstract Icon deviceIcon();

    /** The page's title row and anything which stays put while the list scrolls (search, Add). */
    protected abstract void buildToolbar(String page, FlowLayout toolbar);

    /** The page's contents; called again whenever the device changes. */
    protected abstract void buildBody(String page, FlowLayout body);

    /** Three sentences about the page. */
    protected abstract Component help(String page);

    // ---- layout ----

    @Override
    protected OwoUIAdapter<FlowLayout> createAdapter() {
        return OwoUIAdapter.create(this, Containers::verticalFlow);
    }

    public String page() {
        return page;
    }

    /** Width available to page contents. */
    public int contentWidth() {
        return windowWidth - 2 - (narrow ? 22 : 88) - 2 * Theme.PAD; // 2: the window's border.
    }

    public boolean narrow() {
        return narrow;
    }

    @Override
    protected void build(FlowLayout root) {
        builtFor = Size.of(width, height);
        root.surface(Surface.flat(0x90000000));
        root.horizontalAlignment(HorizontalAlignment.CENTER);
        root.verticalAlignment(VerticalAlignment.CENTER);
        windowWidth = Math.min(width - 8, 420);
        windowHeight = Math.min(height - 8, 250);
        narrow = windowWidth < 370;

        var window = Containers.verticalFlow(Sizing.fixed(windowWidth), Sizing.fixed(windowHeight));
        window.surface(Theme.framed(Theme.WINDOW, Theme.BORDER));
        window.padding(Insets.of(1));
        header = Containers.horizontalFlow(Sizing.fill(100), Sizing.content());
        header.surface((context, c) -> {
            int own = LightState.accent(device() != null ? device() : factsAt(), this.accent);
            context.fillGradient(c.x(), c.y(), c.x() + c.width(), c.y() + c.height(),
                    Theme.mix(Theme.HEADER, own, 0.16f), Theme.HEADER);
            context.fill(c.x(), c.y(), c.x() + c.width(), c.y() + 1, Theme.mix(own, 0xFF000000, 0.15f));
            context.fill(c.x(), c.y() + c.height() - 1, c.x() + c.width(), c.y() + c.height(), 0xFF07090D);
        });
        header.padding(Insets.of(3, 3, 4, 4));
        header.gap(6);
        header.verticalAlignment(VerticalAlignment.CENTER);
        window.child(header);

        var middle = Containers.horizontalFlow(Sizing.fill(100), Sizing.expand());
        sidebar = Containers.verticalFlow(Sizing.fixed(narrow ? 22 : 88), Sizing.fill(100));
        sidebar.surface(Theme.panel(Theme.SIDEBAR));
        sidebar.padding(Insets.of(3));
        sidebar.gap(2);
        middle.child(sidebar);
        frame = Containers.verticalFlow(Sizing.expand(), Sizing.fill(100));
        frame.padding(Insets.of(5, 4, Theme.PAD, Theme.PAD));
        frame.gap(Theme.GAP);
        middle.child(frame);
        window.child(middle);
        root.child(window);

        toastLayer = null;
        refreshHeader();
        buildSidebar();
        buildPage();
    }

    private void buildSidebar() {
        sidebar.configure((FlowLayout bar) -> {
            bar.clearChildren();
            var items = pages();
            listed = ids(items);
            // Many pages are set closer, so that the last of them is still on a small screen.
            boolean close = items.size() > 9;
            bar.gap(close ? 0 : 2);
            for (var item : items) {
                var button = new Btn(narrow ? null : item.label(), item.icon(), Btn.Style.NAV, accent,
                        () -> show(item.id())).selected(item.id().equals(page));
                if (!narrow) button.alignLeft();
                button.id("nav-" + item.id());
                button.horizontalSizing(Sizing.fill(100));
                if (close) button.verticalSizing(Sizing.fixed(14));
                if (narrow) button.tooltip(item.label());
                if (item.grouped()) {
                    var line = Containers.verticalFlow(Sizing.fill(100), Sizing.fixed(5));
                    line.surface((context, c) -> context.fill(c.x() + 3, c.y() + 2, c.x() + c.width() - 3,
                            c.y() + 3, Theme.BORDER));
                    bar.child(line);
                }
                bar.child(button);
            }
        });
    }

    private static List<String> ids(List<Nav> items) {
        return items.stream().map(Nav::id).toList();
    }

    /** Switches to a page of the sidebar. */
    public void show(String next) {
        if (!next.equals(page)) screenful = 0;
        page = next;
        turnedAt = net.minecraft.Util.getMillis();
        if (next.equals("facts") && factsAt() != null) {
            if (facts == null) facts = new FactsPage(factsAt(), accent, this::refresh);
            facts.open();
        }
        buildSidebar();
        buildPage();
    }

    private void buildPage() {
        frame.configure((FlowLayout f) -> {
            f.clearChildren();
            toolbar = Ui.column();
            if (page.equals("facts")) toolbar.child(titleRow(Theme.t("page.facts"), null));
            else buildToolbar(page, toolbar);
            f.child(toolbar);
            body = Ui.column();
            body.padding(Insets.right(5));
            fill(body);
            scroll = new Scroll<>(Sizing.fill(100), Sizing.expand(), body);
            f.child(scroll);
        });
    }

    private void contents(FlowLayout into) {
        var at = device() != null ? device() : factsAt();
        if (page.equals("facts") && facts != null) facts.build(into, narrow ? 2 : 3, 4);
        else {
            if (at != null && page.equals(namePage()) && DeviceNote.mayRename(at)) nameCard(into, at);
            buildBody(page, into);
        }
    }

    /**
     * Fills the page. A block's screen does not scroll: contents too tall for it are shown a screenful at a time,
     * cut between whole cards and rows, with Previous and Next under them.
     */
    private void fill(FlowLayout into) {
        live.clear();
        if (scrolls()) {
            contents(into);
            return;
        }
        var all = Ui.column();
        contents(all);
        all.inflate(Size.of(contentWidth() - 5, 4000));
        var children = new ArrayList<>(all.children());
        var head = header.fullSize().height();
        // Not laid out yet on the first build: measure it, so that a search box under the title counts.
        toolbar.inflate(Size.of(contentWidth(), 1000));
        var tools = toolbar.children().isEmpty() ? 0 : Math.max(16, toolbar.fullSize().height()) + Theme.GAP;
        int room = windowHeight - 2 - (head > 0 ? head : 36) - 5 - Theme.PAD - tools;
        var starts = new ArrayList<Integer>();
        starts.add(0);
        if (all.fullSize().height() > room) {
            int most = room - 16 - Theme.GAP, used = 0;
            for (int i = 0; i < children.size(); i++) {
                int tall = children.get(i).fullSize().height();
                if (used > 0 && used + Theme.GAP + tall > most) {
                    // A heading goes over with what it is the heading of.
                    int from = i > starts.getLast() + 1 && children.get(i - 1) instanceof Txt ? i - 1 : i;
                    starts.add(from);
                    used = from < i ? children.get(from).fullSize().height() + Theme.GAP + tall : tall;
                } else {
                    used += (used > 0 ? Theme.GAP : 0) + tall;
                }
            }
        }
        screenful = Math.clamp(screenful, 0, starts.size() - 1);
        int from = starts.get(screenful), to = screenful + 1 < starts.size() ? starts.get(screenful + 1) : children.size();
        for (var child : children) all.removeChild(child);
        for (var child : children.subList(from, to)) into.child(child);
        if (starts.size() > 1) {
            into.child(Pager.row("sheet", screenful, starts.size(), accent, next -> {
                screenful = next;
                refresh();
            }));
        }
    }

    /** A long list which is not a block's screen may scroll instead of being cut into screenfuls. */
    protected boolean scrolls() {
        return false;
    }

    /** The title row of a page: its name, the "?" tip and, for lists, the Add button. */
    protected FlowLayout titleRow(Component title, Btn add) {
        var row = Ui.row();
        var words = Ui.stretch();
        words.child(Txt.line(title, Theme.TEXT).horizontalSizing(Sizing.fill(100)));
        row.child(words);
        row.child(Ui.iconButton("help", Icon.HELP, Theme.t("help"), () -> openHelp(page.equals("facts") ? FactsPage.help() : help(page))));
        if (add != null) row.child(add);
        return row;
    }

    protected void refreshHeader() {
        header.configure((FlowLayout h) -> {
            h.clearChildren();
            var at = device() != null ? device() : factsAt();
            lit = LightState.of(at);
            h.child(new DeviceArt(() -> LightState.item(at), deviceIcon(), LightState.accent(at, accent), 28));
            var words = Ui.stretch();
            var name = DeviceNote.name(at);
            words.child(Txt.line(name.isEmpty() ? heading() : Component.literal(name), Theme.TEXT)
                    .horizontalSizing(Sizing.fill(100)));
            var note = device() == null ? null : DeviceNote.text(device());
            words.child(Txt.wrapped(note != null ? note : sentence(), note != null ? DeviceNote.colour() : Theme.MUTED)
                    .atMost(2));
            h.child(words);
            // The pill says what the light on the block says; a block without one says its own word.
            h.child(lit != null ? LightState.pill(lit) : pill());
            h.child(Ui.iconButton("close", Icon.CLOSE, Theme.t("close"), this::onClose));
        });
    }

    /** Shows what has changed, without moving the player. */
    protected void refresh() {
        if (uiAdapter == null) return;
        var items = ids(pages());
        if (!items.equals(listed)) {
            // What the player may do changed under an open screen: a page which is no longer theirs is left,
            // with its form.
            if (listed.contains(page) && !items.contains(page)) {
                closeDialog();
                show(items.getFirst());
            } else {
                buildSidebar();
            }
        }
        var focused = focusedId();
        refreshHeader();
        body.configure((FlowLayout b) -> {
            b.clearChildren();
            fill(b);
        });
        restoreFocus(focused);
    }

    /** For a widget of the body which shows a moving number: runs {@code update} now and on {@link #updateLive}. */
    protected void live(Runnable update) {
        update.run();
        live.add(update);
    }

    /** Puts the present numbers into the widgets which show them, rebuilding nothing. */
    protected void updateLive() {
        live.forEach(Runnable::run);
    }

    private record Focused(String id, io.wispforest.owo.ui.core.Component component,
            io.wispforest.owo.ui.core.Component.FocusSource source, int cursor) {
    }

    private Focused focusedId() {
        var handler = uiAdapter.rootComponent.focusHandler();
        var focused = handler.focused();
        if (focused == null) return null;
        int cursor = focused instanceof TextBoxComponent box ? box.getCursorPosition() : -1;
        return new Focused(focused.id(), focused, handler.lastFocusSource(), cursor);
    }

    private void restoreFocus(Focused before) {
        if (before == null) return;
        var handler = uiAdapter.rootComponent.focusHandler();
        if (before.component.root() == uiAdapter.rootComponent) return;
        var again = before.id == null ? null : find(before.id);
        handler.focus(again, before.source);
        if (again instanceof TextBoxComponent box && before.cursor >= 0) box.moveCursorTo(before.cursor, false);
    }

    /** The component with this id which is on screen now, or null. */
    public io.wispforest.owo.ui.core.Component find(String id) {
        return uiAdapter == null ? null : uiAdapter.rootComponent.childById(io.wispforest.owo.ui.core.Component.class, id);
    }

    public FlowLayout rootComponent() {
        return uiAdapter.rootComponent;
    }

    // ---- dialogs ----

    public Dialog dialog() {
        return dialog;
    }

    public void open(Dialog next) {
        closePopup();
        dialog = next;
        next.rebuild = this::buildDialog;
        dropFocus();
        buildDialog();
    }

    /** What opened a dialog must not keep the focus under it: Enter is for the dialog. */
    private void dropFocus() {
        uiAdapter.rootComponent.focusHandler().focus(null, null);
    }

    private void buildDialog() {
        var root = uiAdapter.rootComponent;
        var focused = focusedId();
        if (dialogLayer != null) root.removeChild(dialogLayer);
        dialogLayer = null;
        if (dialog == null) return;
        var current = dialog;
        int boxWidth = Math.min(Math.max(220, windowWidth * 2 / 3), width - 16);
        current.checks.clear();
        current.content = Ui.column();
        current.content.gap(Theme.FIELD_GAP);
        current.content.padding(Insets.right(5));
        current.body.accept(current);

        var box = Containers.verticalFlow(Sizing.fixed(boxWidth), Sizing.content());
        box.surface(Theme.framed(0xFF1B212C, accent));
        box.padding(Insets.of(Theme.PAD));
        box.gap(Theme.GAP);
        var top = Ui.row();
        var words = Ui.stretch();
        words.child(Txt.line(current.title, Theme.TEXT).horizontalSizing(Sizing.fill(100)));
        top.child(words);
        top.child(Ui.iconButton("dialog-close", Icon.CLOSE, Theme.t("close"), this::cancelDialog));
        box.child(top);

        current.content.inflate(Size.of(boxWidth - 2 * Theme.PAD, 2000));
        int natural = current.content.fullSize().height();
        int room = height - 8 - 2 * Theme.PAD - 16 - 16 - 2 * Theme.GAP - (current.error == null ? 0 : 24);
        boolean overflows = natural > room;
        var area = new Scroll<>(Sizing.fill(100), Sizing.fixed(overflows ? cut(current.content, room - 13) : natural),
                current.content);
        area.id("dialog-scroll");
        box.child(area);
        if (overflows) box.child(new MoreBelow(area));
        if (current.error != null) {
            current.errorText = Txt.wrapped(current.error, Theme.BAD);
            box.child(current.errorText);
        }
        var buttons = Ui.row();
        buttons.horizontalAlignment(HorizontalAlignment.RIGHT);
        buttons.child(Ui.button("dialog-cancel", Theme.t("cancel"), null, Btn.Style.NORMAL, accent,
                this::cancelDialog));
        current.saveButton = Ui.button("dialog-save", current.confirm, null,
                current.danger ? Btn.Style.DANGER : Btn.Style.PRIMARY, accent, () -> {
                    if (current.valid()) {
                        current.error = null;
                        current.save.run();
                    }
                });
        current.saveButton.enabled(current.valid());
        buttons.child(current.saveButton);
        box.child(buttons);

        dialogLayer = layer(100, 0xB0000000, null);
        dialogLayer.horizontalAlignment(HorizontalAlignment.CENTER);
        dialogLayer.verticalAlignment(VerticalAlignment.CENTER);
        dialogLayer.child(box);
        root.child(dialogLayer);
        restoreFocus(focused);
        // A rebuilt body starts at the top; keep the control in use in view.
        var now = root.focusHandler().focused();
        for (var parent = now == null ? null : now.parent(); parent != null; parent = parent.parent()) {
            if (parent == area) {
                if (now.y() < area.y() || now.y() + now.height() > area.y() + area.height()) area.scrollTo(now);
                break;
            }
        }
    }

    /** A height up to {@code room} which ends between two fields rather than through one, if one is near enough. */
    private static int cut(FlowLayout content, int room) {
        int end = 0, best = 0;
        for (var child : content.children()) {
            end += child.fullSize().height();
            if (end <= room) best = end;
            end += Theme.FIELD_GAP;
        }
        return Math.max(24, best >= room * 3 / 5 ? best : room);
    }

    /** Closes the dialog without asking: it was saved, or the answer was "discard". */
    public void closeDialog() {
        dialog = behind;
        behind = null;
        closePopup();
        buildDialog();
    }

    /** Cancel, Esc or the cross: asks first if something would be lost. */
    public void cancelDialog() {
        if (dialog == null) return;
        if (!dialog.dirty()) {
            closeDialog();
            return;
        }
        var editing = dialog;
        var discard = new Dialog(Theme.t("discard.title"), Theme.t("discard.yes"),
                d -> d.add(Txt.wrapped(Theme.t("discard.text"), Theme.MUTED)), () -> {
                    behind = null;
                    closeDialog();
                }).danger();
        behind = editing;
        dialog = discard;
        discard.rebuild = this::buildDialog;
        dropFocus();
        buildDialog();
    }

    /** Asks once before something is removed or replaced. */
    public void confirm(Component title, Component text, Component yes, Runnable action) {
        open(new Dialog(title, yes, d -> d.add(Txt.wrapped(text, Theme.MUTED)), () -> {
            closeDialog();
            action.run();
        }).danger());
    }

    public void openHelp(Component text) {
        var layer = layer(200, 0x60000000, this::closePopup);
        var box = Containers.verticalFlow(Sizing.fixed(Math.min(230, width - 16)), Sizing.content());
        box.surface(Theme.framed(0xFF1B212C, accent));
        box.padding(Insets.of(Theme.PAD));
        box.gap(Theme.GAP);
        box.child(Txt.wrapped(text, Theme.TEXT));
        var buttons = Ui.row();
        buttons.horizontalAlignment(HorizontalAlignment.RIGHT);
        buttons.child(Ui.button("popup-close", Theme.t("got_it"), null, Btn.Style.PRIMARY, accent, this::closePopup));
        box.child(buttons);
        layer.horizontalAlignment(HorizontalAlignment.CENTER);
        layer.verticalAlignment(VerticalAlignment.CENTER);
        layer.child(box);
        showPopup(layer);
    }

    // ---- dropdowns ----

    /** A button showing the current choice, which opens the list of them. */
    public Btn dropdown(String id, List<Option> options, String value, Consumer<String> changed) {
        var current = options.stream().filter(o -> o.value().equals(value)).findFirst()
                .orElse(options.isEmpty() ? new Option("", Component.empty()) : options.getFirst());
        var button = new Btn[1];
        var shown = current.label().copy().append("  \u25BE");
        button[0] = Ui.button(id, shown, current.icon(), Btn.Style.NORMAL, accent,
                () -> openList(button[0], options, current.value(), next -> {
                    button[0].label(options.stream().filter(o -> o.value().equals(next)).findFirst()
                            .orElse(current).label().copy().append("  \u25BE"));
                    changed.accept(next);
                }));
        button[0].alignLeft();
        button[0].horizontalSizing(Sizing.fill(100));
        return button[0];
    }

    private void openList(Btn anchor, List<Option> options, String value, Consumer<String> chosen) {
        var layer = layer(200, 0, this::closePopup);
        int w = Math.max(anchor.width(), 100);
        var list = Containers.verticalFlow(Sizing.fill(100), Sizing.content());
        list.padding(Insets.right(5));
        for (var option : options) {
            var item = new Btn(option.label(), option.icon(), Btn.Style.GHOST, accent, () -> {
                closePopup();
                chosen.accept(option.value());
                var again = find(anchor.id());
                if (again != null) uiAdapter.rootComponent.focusHandler().focus(again,
                        io.wispforest.owo.ui.core.Component.FocusSource.KEYBOARD_CYCLE);
            }).selected(option.value().equals(value));
            item.alignLeft();
            item.id("option-" + option.value());
            item.horizontalSizing(Sizing.fill(100));
            list.child(item);
        }
        int wanted = options.size() * 16;
        int below = height - anchor.y() - anchor.height() - 8, above = anchor.y() - 8;
        boolean down = below >= wanted || below >= above;
        int h = Math.max(16, Math.min(wanted, (down ? below : above) - 4));
        var box = Containers.verticalFlow(Sizing.fixed(w), Sizing.content());
        box.surface(Theme.framed(0xFF1B212C, accent));
        box.padding(Insets.of(2));
        var area = new Scroll<>(Sizing.fill(100), Sizing.fixed(h), list);
        area.id("popup-scroll");
        box.child(area);
        box.positioning(Positioning.absolute(anchor.x(), down ? anchor.y() + anchor.height() : anchor.y() - h - 4));
        layer.child(box);
        showPopup(layer);
    }

    private void showPopup(FlowLayout layer) {
        closePopup();
        popupLayer = layer;
        uiAdapter.rootComponent.child(layer);
    }

    public void closePopup() {
        if (popupLayer != null) uiAdapter.rootComponent.removeChild(popupLayer);
        popupLayer = null;
    }

    public boolean popupOpen() {
        return popupLayer != null;
    }

    /** A screenful over everything which takes every click; {@code outside} runs for a click beside its contents. */
    private FlowLayout layer(int z, int shade, Runnable outside) {
        var layer = new Layer(outside);
        layer.surface(Surface.flat(shade));
        layer.zIndex(z);
        layer.positioning(Positioning.absolute(0, 0));
        return layer;
    }

    private static final class Layer extends FlowLayout {
        private final Runnable outside;

        Layer(Runnable outside) {
            super(Sizing.fill(100), Sizing.fill(100), FlowLayout.Algorithm.VERTICAL);
            this.outside = outside;
        }

        @Override
        public boolean onMouseDown(double mouseX, double mouseY, int button) {
            boolean inside = children().stream().anyMatch(c -> c.isInBoundingBox(x() + mouseX, y() + mouseY));
            super.onMouseDown(mouseX, mouseY, button);
            if (!inside && outside != null) outside.run();
            return true;
        }

        @Override
        public boolean onMouseScroll(double mouseX, double mouseY, double amount) {
            super.onMouseScroll(mouseX, mouseY, amount);
            return true;
        }
    }

    // ---- toasts ----

    public void toast(Component text, boolean ok, Runnable undo) {
        toasts.removeIf(t -> t.text.equals(text));
        toasts.add(new Toast(text, ok, undo));
        if (toasts.size() > 3) toasts.removeFirst();
        buildToasts();
    }

    /** What the toasts on screen say. */
    public List<Component> toastTexts() {
        return toasts.stream().map(t -> t.text).toList();
    }

    private void buildToasts() {
        var root = uiAdapter.rootComponent;
        if (toastLayer != null) root.removeChild(toastLayer);
        toastLayer = null;
        if (toasts.isEmpty()) return;
        // A new layer every time: a layout which was mounted before does not lay new children out again.
        toastLayer = Containers.verticalFlow(Sizing.fixed(Math.min(260, width - 16)), Sizing.content());
        toastLayer.gap(2);
        toastLayer.zIndex(300);
        toastLayer.configure((FlowLayout layer) -> {
            layer.clearChildren();
            for (var toast : toasts) {
                var row = Ui.row();
                row.padding(Insets.of(3, 3, 6, 4));
                row.surface(Theme.framed(0xFF0E1218, toast.ok ? Theme.GOOD : Theme.BAD));
                row.child(new IconView(toast.ok ? Icon.CHECK : Icon.WARN, toast.ok ? Theme.GOOD : Theme.BAD));
                var words = Ui.stretch();
                words.child(Txt.wrapped(toast.text, Theme.TEXT));
                row.child(words);
                if (toast.undo != null) {
                    row.child(Ui.button("toast-undo", Theme.t("undo"), Icon.UNDO, Btn.Style.NORMAL, accent, () -> {
                        toasts.remove(toast);
                        buildToasts();
                        toast.undo.run();
                    }));
                }
                layer.child(row);
            }
        });
        // Along the bottom edge, centred. Not laid out beforehand: that would leave the children unmounted.
        toastLayer.positioning(Positioning.relative(50, 98));
        root.child(toastLayer);
    }

    @Override
    public void tick() {
        super.tick();
        if (facts != null && page.equals("facts")) facts.tick();
        var at = device() != null ? device() : factsAt();
        if (uiAdapter != null && at != null && LightState.of(at) != lit) refreshHeader();
        if (at != null && uiAdapter != null) DeviceNote.tick(at, () -> {
            // The screen may have been left while the answer was on its way.
            if (net.minecraft.client.Minecraft.getInstance().screen != this) return;
            refreshHeader();
            if (page.equals(namePage())) refresh();
        });
        boolean changed = false;
        for (var it = toasts.iterator(); it.hasNext();) {
            if (--it.next().ticks <= 0) {
                it.remove();
                changed = true;
            }
        }
        if (changed && uiAdapter != null) buildToasts();
    }

    /** A new page comes up out of the window's own colour, over a few frames. */
    @Override
    public void render(net.minecraft.client.gui.GuiGraphics g, int mouseX, int mouseY, float delta) {
        super.render(g, mouseX, mouseY, delta);
        long since = net.minecraft.Util.getMillis() - turnedAt;
        if (since >= FADE_MILLIS || frame == null || dialog != null || popupLayer != null) return;
        int alpha = (int) (0xC0 * (1 - since / (float) FADE_MILLIS));
        g.pose().pushPose();
        g.pose().translate(0, 0, 90);
        g.fill(frame.x(), frame.y(), frame.x() + frame.width(), frame.y() + frame.height(),
                alpha << 24 | Theme.WINDOW & 0xFFFFFF);
        g.pose().popPose();
    }

    // ---- resizing and keys ----

    @Override
    protected void init() {
        super.init();
        if (uiAdapter == null || builtFor == null || builtFor.equals(Size.of(width, height))) return;
        // A different window: lay everything out again. Forms keep their values in their models.
        var focused = focusedId();
        var root = uiAdapter.rootComponent;
        popupLayer = null;
        dialogLayer = null;
        root.configure((FlowLayout r) -> {
            r.clearChildren();
            build(r);
        });
        buildDialog();
        buildToasts();
        restoreFocus(focused);
    }

    private ParentComponent topLayer() {
        return popupLayer != null ? popupLayer : dialogLayer != null ? dialogLayer : uiAdapter.rootComponent;
    }

    /** Tab moves through the controls of whatever is in front, scrolling them into view. */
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
            if (popupLayer != null) closePopup();
            else if (dialog != null) cancelDialog();
            else onClose();
            return true;
        }
        if (key == GLFW.GLFW_KEY_TAB) {
            cycle((modifiers & GLFW.GLFW_MOD_SHIFT) == 0);
            return true;
        }
        var focused = uiAdapter.rootComponent.focusHandler().focused();
        boolean enter = key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER;
        // A control which has no use for Enter leaves it to the dialog.
        if (focused instanceof Widget && focused.onKeyPress(key, scan, modifiers)) return true;
        if (enter && dialog != null && dialog.saveButton != null && dialog.saveButton.enabled()) {
            Theme.click();
            dialog.saveButton.press(0, 0);
            return true;
        }
        if (focused == null || focused instanceof Widget) return false;
        focused.onKeyPress(key, scan, modifiers);
        return true;
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
