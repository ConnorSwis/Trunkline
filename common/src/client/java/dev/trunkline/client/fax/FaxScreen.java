package dev.trunkline.client.fax;

import dev.trunkline.client.ui.Btn;
import dev.trunkline.client.ui.DeviceReset;
import dev.trunkline.client.ui.DeviceNote;
import dev.trunkline.client.ui.Icon;
import dev.trunkline.client.ui.Pager;
import dev.trunkline.client.ui.TextInput;
import dev.trunkline.client.ui.Theme;
import dev.trunkline.client.ui.Txt;
import dev.trunkline.client.ui.Ui;
import dev.trunkline.mod.DeviceGrants;
import dev.trunkline.mod.fax.FaxAction;
import dev.trunkline.mod.fax.FaxMenu;
import dev.trunkline.mod.fax.FaxPackets;
import dev.trunkline.mod.fax.FaxView;
import dev.trunkline.platform.ClientPlatform;
import io.wispforest.owo.ui.base.BaseComponent;
import io.wispforest.owo.ui.base.BaseOwoHandledScreen;
import io.wispforest.owo.ui.component.TextBoxComponent;
import io.wispforest.owo.ui.container.Containers;
import io.wispforest.owo.ui.container.FlowLayout;
import io.wispforest.owo.ui.core.Insets;
import io.wispforest.owo.ui.core.OwoUIAdapter;
import io.wispforest.owo.ui.core.OwoUIDrawContext;
import io.wispforest.owo.ui.core.Positioning;
import io.wispforest.owo.ui.core.Sizing;
import io.wispforest.owo.ui.core.Surface;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;

/**
 * The fax machine: slots and inventory on the left; dialling, received and sent faxes and setup on the right,
 * with the page's main button fixed at the bottom. Player text is shown as literal text.
 */
public final class FaxScreen extends BaseOwoHandledScreen<FlowLayout, FaxMenu> {
    private static final int ACCENT = Theme.FAX;
    private static final int WIDE = 340;
    private static final int TALL = 232;
    private static final int LEFT = 176;

    private FaxView view;
    private FlowLayout window;
    private String tab = "send";
    private final Map<String, String> form = new HashMap<>();
    private boolean advanced;
    /** "" for the tab itself, "contacts", "blocked", "computers" or "reset" for the page opened from it. */
    private String list = "";
    private int listPage;
    private Component notice;
    private boolean noticeOk;
    private int noticeTicks;
    private FlowLayout tabs;
    private FlowLayout note;
    private FlowLayout body;
    private FlowLayout footer;
    private dev.trunkline.client.ui.FactsPage facts;

    public FaxScreen(FaxMenu menu, Inventory inventory, Component title) {
        super(menu, inventory, title);
        imageWidth = WIDE;
        imageHeight = TALL;
    }

    public FaxView view() {
        return view;
    }

    void update(FaxView next) {
        boolean reading = view != null && !view.reading().equals(next.reading());
        view = next;
        if (reading) listPage = 0;
        rebuild();
    }

    void answer(boolean ok, String key) {
        var code = key.substring(key.lastIndexOf('.') + 1);
        notice = Component.translatableWithFallback(key, "Failed: " + code);
        noticeOk = ok;
        noticeTicks = 80;
        rebuild();
    }

    /** Switches the right panel. */
    public void show(String next) {
        tab = next;
        list = "";
        listPage = 0;
        if (view != null && !view.reading().isEmpty()) send(new FaxAction.Read(0));
        if (next.equals("facts") && view != null) {
            if (facts == null) facts = new dev.trunkline.client.ui.FactsPage(view.pos(), ACCENT, this::rebuild);
            facts.open();
        }
        rebuild();
    }

    private static void send(FaxAction action) {
        ClientPlatform.get().send(new FaxPackets.Act(action));
    }

    private static Component say(String key, Object... args) {
        return Component.translatable("gui.trunkline.fax." + key, args);
    }

    @Override
    protected OwoUIAdapter<FlowLayout> createAdapter() {
        return OwoUIAdapter.create(this, Containers::verticalFlow);
    }

    @Override
    protected void init() {
        // The smallest window the game has is narrower than the machine: its right panel gives way.
        imageWidth = Math.min(WIDE, width);
        super.init();
        // The library keeps the layout when the game window changes size; the slots have moved by then.
        if (window != null) {
            window.horizontalSizing(Sizing.fixed(imageWidth));
            window.positioning(Positioning.absolute(leftPos, topPos));
            rebuild();
        }
    }

    @Override
    protected void build(FlowLayout root) {
        root.surface(Surface.flat(0x90000000));
        window = Containers.horizontalFlow(Sizing.fixed(imageWidth), Sizing.fixed(TALL));
        window.surface(Theme.framed(Theme.WINDOW, Theme.BORDER));
        window.positioning(Positioning.absolute(leftPos, topPos));
        window.child(new Machine());
        var right = Containers.verticalFlow(Sizing.expand(), Sizing.fill(100));
        right.padding(imageWidth < WIDE ? Insets.of(4, 4, 1, 1) : Insets.of(4));
        right.gap(3);
        note = Ui.column();
        right.child(note);
        tabs = Containers.horizontalFlow(Sizing.fill(100), Sizing.content());
        tabs.gap(0);
        right.child(tabs);
        // Nothing on this screen scrolls: each page fits, and long lists turn pages.
        body = Ui.column();
        body.verticalSizing(Sizing.expand());
        right.child(body);
        footer = Ui.column();
        footer.gap(2);
        right.child(footer);
        window.child(right);
        root.child(window);
        rebuild();
    }

    /** The name of the slots, the number and what the printer is doing; the slots are drawn over it. */
    private final class Machine extends BaseComponent {
        Machine() {
            sizing(Sizing.fixed(LEFT), Sizing.fill(100));
        }

        @Override
        public void draw(OwoUIDrawContext g, int mouseX, int mouseY, float partialTicks, float delta) {
            Theme.rounded(g, x + 2, y + 2, width - 2, height - 4, Theme.SIDEBAR);
            var number = view == null ? Component.empty() : view.number().isEmpty() ? say("no_number")
                    : Component.literal(view.number());
            var light = view == null ? null : dev.trunkline.client.ui.LightState.of(view.pos());
            if (view != null) {
                dev.trunkline.client.ui.DeviceArt.draw(g, dev.trunkline.client.ui.LightState.item(view.pos()),
                        Icon.PHONE, ACCENT, x + 18, y + 77, 1.5f);
                if (light != null) {
                    Theme.lamp(g, x + LEFT - 14, y + 8, dev.trunkline.client.ui.LightState.colour(light),
                            light != dev.trunkline.mod.block.Lights.OFF);
                }
            }
            var own = view == null ? "" : DeviceNote.name(view.pos());
            text(g, own.isEmpty() ? title : Component.literal(own), 8, 6, Theme.TEXT, 150);
            text(g, number, 8, 16, view != null && view.line().equals("online") ? Theme.GOOD : Theme.WARN, 80);
            if (view != null) {
                var printer = say("printer." + view.printer());
                int w = Math.min(84, font.width(printer));
                text(g, printer, 170 - w, 16,
                        view.printer().equals("ready") || view.printer().equals("printing") ? Theme.MUTED : Theme.WARN, 84);
            }
            text(g, say("slot.document"), FaxMenu.DOCUMENT_X - 1, 26, Theme.MUTED, 56);
            text(g, say("slot.paper"), FaxMenu.PAPER_X - 1, 26, Theme.MUTED, 56);
            text(g, say("slot.ink"), FaxMenu.INK_X - 1, 26, Theme.MUTED, 40);
            text(g, say("slot.output"), 8, 57, Theme.MUTED, 160);
            text(g, say("slot.inventory"), 8, 107, Theme.MUTED, 160);
            for (var slot : menu.slots) {
                Theme.framed(g, x + slot.x - 1, y + slot.y - 1, 18, 18, Theme.FIELD, Theme.BORDER);
            }
        }

        private void text(OwoUIDrawContext g, Component text, int left, int top, int colour, int most) {
            var clipped = font.substrByWidth(text, most);
            g.drawString(font, net.minecraft.locale.Language.getInstance().getVisualOrder(clipped), x + left, y + top,
                    colour, false);
        }
    }

    @Override
    protected void renderLabels(GuiGraphics g, int mouseX, int mouseY) {
        // The left panel writes its own.
    }

    @Override
    protected void containerTick() {
        super.containerTick();
        if (view != null) DeviceNote.tick(view.pos(), this::rebuild);
        if (facts != null && tab.equals("facts")) facts.tick();
        if (noticeTicks > 0 && --noticeTicks == 0) rebuild();
    }

    private void rebuild() {
        if (body == null) return;
        note.configure((FlowLayout n) -> {
            n.clearChildren();
            // An answer takes the sentence's place for a moment, so that the page below keeps its room.
            if (noticeTicks > 0) n.child(Txt.wrapped(notice, noticeOk ? Theme.GOOD : Theme.BAD).atMost(3));
            else if (view != null) DeviceNote.banner(n, view.pos());
        });
        var handler = uiAdapter.rootComponent.focusHandler();
        // There is no focus handler before the first layout.
        var focused = handler == null ? null : handler.focused();
        var focusedId = focused == null ? null : focused.id();
        int cursor = focused instanceof TextBoxComponent box ? box.getCursorPosition() : -1;
        var source = handler == null ? null : handler.lastFocusSource();
        tabs.configure((FlowLayout row) -> {
            row.clearChildren();
            for (var id : List.of("send", "inbox", "sent", "setup")) {
                var button = Ui.button("tab-" + id, say("tab." + id), null, Btn.Style.GHOST, ACCENT, () -> show(id))
                        .selected(id.equals(tab));
                // As wide as its word needs, so that all four fit.
                if (imageWidth < WIDE) button.tight();
                button.horizontalSizing(Sizing.fixed(font.width(say("tab." + id)) + (imageWidth < WIDE ? 6 : 8)));
                row.child(button);
            }
            var about = Ui.iconButton("tab-facts", Icon.HELP, Theme.t("page.facts"), () -> show("facts"))
                    .selected(tab.equals("facts"));
            row.child(about);
        });
        body.configure((FlowLayout b) -> b.clearChildren());
        footer.configure((FlowLayout f) -> f.clearChildren());
        if (view != null && list.equals("contacts")) {
            contacts();
        } else if (view != null && list.equals("blocked")) {
            blocked();
        } else if (view != null && list.equals("computers") && view.manage()) {
            computers();
        } else if (view != null && list.equals("name") && view.manage()) {
            namePage();
        } else if (view != null && list.equals("reset") && view.manage()) {
            confirmReset();
        } else if (view != null) {
            switch (tab) {
                case "inbox" -> inbox();
                case "sent" -> sent();
                case "setup" -> setup();
                case "facts" -> facts.build(body, 2, 3);
                default -> dial();
            }
        }
        if (focusedId != null && focused.root() != uiAdapter.rootComponent) {
            var again = uiAdapter.rootComponent.childById(io.wispforest.owo.ui.core.Component.class, focusedId);
            handler.focus(again, source);
            if (again instanceof TextBoxComponent box && cursor >= 0) box.moveCursorTo(cursor, false);
        }
    }

    private TextInput input(String id, int max, String hint) {
        return new TextInput(id, form.getOrDefault(id, ""), max, say(hint), value -> form.put(id, value));
    }

    private String field(String id) {
        return form.getOrDefault(id, "");
    }

    private Btn button(String id, Component label, Btn.Style style, Runnable action) {
        return Ui.button(id, label, null, style, ACCENT, action);
    }

    private void main(String id, Component label, Icon icon, Runnable action) {
        var out = Ui.button(id, label, icon, Btn.Style.PRIMARY, ACCENT, action);
        out.horizontalSizing(Sizing.fill(100));
        footer.child(out);
    }

    /** The main button of the setup page with Reset beside it, so that the page needs no more room. */
    private void mainWithReset(String id, Component label, Icon icon, Runnable action) {
        var row = Ui.row();
        row.gap(2);
        var words = Ui.stretch();
        var out = Ui.button(id, label, icon, Btn.Style.PRIMARY, ACCENT, action);
        out.horizontalSizing(Sizing.fill(100));
        words.child(out);
        row.child(words);
        row.child(Ui.iconButton("device-name", Icon.PENCIL, Theme.t("device_name"), () -> {
            form.put("device-name", DeviceNote.name(view.pos()));
            open("name");
        }));
        row.child(Ui.iconButton("reset-device", Icon.RESET, DeviceReset.label(), () -> open("reset")));
        footer.child(row);
    }

    private void namePage() {
        line(body, Theme.t("device_name"), Theme.TEXT);
        body.child(input("device-name", dev.trunkline.core.router.RouterState.MAX_NAME, "name_hint").component());
        main("save-name", say("save"), Icon.CHECK, () -> {
            DeviceNote.rename(view.pos(), field("device-name"));
            open("");
        });
        main("cancel-name", Theme.t("cancel"), Icon.BACK, () -> open(""));
    }

    private void confirmReset() {
        line(body, DeviceReset.title(), Theme.TEXT);
        body.child(Txt.wrapped(DeviceReset.warning(), Theme.MUTED));
        var yes = Ui.button("reset-yes", DeviceReset.label(), Icon.RESET, Btn.Style.DANGER, ACCENT,
                () -> DeviceReset.send(this, view.pos()));
        yes.horizontalSizing(Sizing.fill(100));
        footer.child(yes);
        main("reset-no", Theme.t("cancel"), Icon.BACK, () -> open(""));
    }

    private Component name(String number) {
        var bare = number.split("@")[0];
        return Component.literal(view.contacts().stream()
                .filter(c -> c.number().equals(number) || c.number().equals(bare))
                .map(FaxView.Contact::name).findFirst().orElse(number));
    }

    private static void line(FlowLayout into, Component text, int colour) {
        into.child(Txt.wrapped(text, colour));
    }

    /** One line, cut short with the whole of it in the tooltip. */
    private static void brief(FlowLayout into, Component text, int colour) {
        var out = Txt.line(text, colour);
        out.horizontalSizing(Sizing.fill(100));
        into.child(out);
    }

    private Btn wide(String id, Component label, Btn.Style style, Runnable action) {
        var out = button(id, label, style, action);
        out.horizontalSizing(Sizing.fill(100));
        return out;
    }

    /** For a button of one line's height; the whole of it is then in the tooltip. */
    private Component clipped(Component text, int most) {
        if (font.width(text) <= most) return text;
        return Component.literal(font.plainSubstrByWidth(text.getString(), most - font.width("...")) + "...");
    }

    private void open(String next) {
        list = next;
        listPage = 0;
        rebuild();
    }

    /** Adds "Previous, Next" to the footer when {@code pages} are more than one, and keeps the number in range. */
    private void pager(String id, int pages) {
        listPage = Math.clamp(listPage, 0, Math.max(0, pages - 1));
        if (pages > 1) {
            footer.child(Pager.row(id, listPage, pages, ACCENT, to -> {
                listPage = to;
                rebuild();
            }));
        }
    }

    /** The part of a list which the page now open shows. */
    private <T> List<T> paged(List<T> all, int each) {
        pager("list", (all.size() + each - 1) / each);
        return all.subList(Math.min(listPage * each, all.size()), Math.min((listPage + 1) * each, all.size()));
    }

    private void dial() {
        Txt status;
        if (view.forwarding() != 0) {
            status = Txt.wrapped(say("forwarding", Component.literal(view.document()), view.documentPages()),
                    Theme.TEXT);
        } else if (!view.documentProblem().isEmpty()) {
            status = Txt.wrapped(say("problem." + view.documentProblem()), Theme.BAD);
        } else if (view.documentPages() == 0) {
            status = Txt.wrapped(say("put_document"), Theme.MUTED);
        } else {
            status = Txt.wrapped(say("ready_to_send", Component.literal(view.document()), view.documentPages()),
                    Theme.TEXT);
        }
        body.child(status.atMost(3));
        var number = input("to", 128, "to_hint");
        body.child(number.component());
        var pad = Ui.column();
        pad.gap(2);
        var keys = List.of("1", "2", "3", "4", "5", "6", "7", "8", "9", "*", "0", "#");
        for (int row = 0; row < 4; row++) {
            var line = Ui.row();
            line.gap(2);
            for (int col = 0; col < 3; col++) {
                var key = keys.get(row * 3 + col);
                var digit = button("key-" + key, Component.literal(key), Btn.Style.NORMAL, () -> {
                    number.box().setValue(number.value() + key);
                    rebuild();
                });
                digit.horizontalSizing(Sizing.fixed(40));
                line.child(digit);
            }
            pad.child(line);
        }
        body.child(pad);
        var under = Ui.row();
        under.gap(2);
        under.child(button("contacts-open", say("contacts_open"), Btn.Style.NORMAL, () -> open("contacts")));
        if (view.forwarding() != 0) {
            under.child(button("forward-cancel", say("use_slot"), Btn.Style.NORMAL,
                    () -> send(new FaxAction.Forward(0))));
        }
        body.child(under);
        main("send", say("send"), Icon.PHONE, () -> send(new FaxAction.Send(field("to"))));
    }

    /** The contacts, to pick one or forget one, and the box which saves the number typed. */
    private void contacts() {
        if (view.contacts().isEmpty()) line(body, say("no_contacts"), Theme.MUTED);
        for (var contact : paged(view.contacts(), 3)) {
            var row = Ui.row();
            row.gap(2);
            var whole = Component.literal(contact.name() + "  " + contact.number());
            var pick = button("contact-" + contact.name(), clipped(whole, view.manage() ? 98 : 118),
                    Btn.Style.NORMAL, () -> {
                        form.put("to", contact.number());
                        tab = "send";
                        open("");
                    });
            pick.alignLeft();
            pick.horizontalSizing(Sizing.expand());
            pick.verticalSizing(Sizing.fixed(16));
            pick.tooltip(whole);
            row.child(pick);
            if (view.manage()) {
                var forget = Ui.iconButton("forget-" + contact.name(), Icon.TRASH, say("delete"),
                        () -> send(new FaxAction.DeleteContact(contact.name())));
                row.child(forget);
            }
            body.child(row);
        }
        brief(body, say("save_number"), Theme.MUTED);
        body.child(input("to", 128, "to_hint").component());
        body.child(input("name", 32, "name_hint").component());
        body.child(wide("save-contact", say("save"), Btn.Style.NORMAL,
                () -> send(new FaxAction.SaveContact(field("name"), field("to")))));
        main("list-close", say("back"), Icon.BACK, () -> open(""));
    }

    private void blocked() {
        brief(body, say("blocked"), Theme.MUTED);
        for (var number : paged(view.blocked(), 5)) {
            var out = wide("unblock-" + number, clipped(say("unblock", Component.literal(number)), 118),
                    Btn.Style.NORMAL,
                    () -> send(new FaxAction.Unblock(number)));
            out.verticalSizing(Sizing.fixed(16));
            out.tooltip(say("unblock", Component.literal(number)));
            body.child(out);
        }
        main("list-close", say("back"), Icon.BACK, () -> open(""));
    }

    /** The text of the fax being read, cut into screenfuls: each holds the page number and its lines. */
    private void reading() {
        int most = DeviceNote.text(view.pos()) == null && noticeTicks == 0 ? 13 : 10;
        var screens = new java.util.ArrayList<Map.Entry<Integer, String>>();
        for (int page = 0; page < view.reading().size(); page++) {
            var lines = font.getSplitter().splitLines(view.reading().get(page), imageWidth - LEFT - 10,
                    net.minecraft.network.chat.Style.EMPTY);
            for (int from = 0; from == 0 || from < lines.size(); from += most) {
                var text = lines.subList(from, Math.min(lines.size(), from + most)).stream()
                        .map(net.minecraft.network.chat.FormattedText::getString)
                        .collect(java.util.stream.Collectors.joining("\n"));
                screens.add(Map.entry(page, text));
            }
        }
        pager("page", screens.size());
        var shown = screens.get(listPage);
        brief(body, Component.translatable("item.trunkline.fax_page.page", shown.getKey() + 1, view.reading().size()),
                Theme.MUTED);
        line(body, Component.literal(shown.getValue()), Theme.TEXT);
        main("read-close", say("close_fax"), Icon.BACK, () -> send(new FaxAction.Read(0)));
    }

    private void inbox() {
        if (!view.reading().isEmpty()) {
            reading();
            return;
        }
        if (view.received().isEmpty()) line(body, say("no_faxes"), Theme.MUTED);
        for (var fax : paged(view.received(), 1)) {
            var card = Ui.card();
            brief(card, name(fax.from()), Theme.TEXT);
            if (!fax.title().isEmpty()) brief(card, Component.literal(fax.title()), Theme.TEXT);
            brief(card, say(fax.verified() ? "verified" : "unverified"), fax.verified() ? Theme.GOOD : Theme.WARN);
            brief(card, say("printed", fax.printed(), fax.pages()), Theme.MUTED);
            brief(card, Component.literal(FaxPageScreen.time(fax.at())), Theme.MUTED);
            var first = Ui.row();
            first.gap(2);
            first.child(button("read-" + fax.seq(), say("read"), Btn.Style.PRIMARY,
                    () -> send(new FaxAction.Read(fax.seq()))));
            first.child(button("forward-" + fax.seq(), say("forward"), Btn.Style.NORMAL, () -> {
                send(new FaxAction.Forward(fax.seq()));
                show("send");
            }));
            card.child(first);
            // With automatic printing off, an unprinted fax waits for this button.
            if (fax.printed() == fax.pages() || !view.autoPrint()) {
                card.child(button("print-" + fax.seq(), say(fax.printed() == fax.pages() ? "print_again" : "print"),
                        Btn.Style.NORMAL, () -> send(new FaxAction.PrintAgain(fax.seq()))));
            }
            if (view.manage()) {
                var last = Ui.row();
                last.gap(2);
                last.child(button("block-" + fax.seq(), say("block"), Btn.Style.NORMAL,
                        () -> send(new FaxAction.Block(fax.from()))));
                last.child(button("delete-" + fax.seq(), say("delete"), Btn.Style.DANGER,
                        () -> send(new FaxAction.Delete(fax.seq()))));
                card.child(last);
            }
            body.child(card);
        }
    }

    private void sent() {
        if (view.sent().isEmpty()) line(body, say("nothing_sent"), Theme.MUTED);
        for (var fax : paged(view.sent(), 2)) {
            var card = Ui.card();
            brief(card, name(fax.to()), Theme.TEXT);
            if (!fax.title().isEmpty()) brief(card, Component.literal(fax.title()), Theme.TEXT);
            boolean ok = fax.state().equals("receipt") || fax.state().equals("delivered");
            brief(card, Component.translatableWithFallback("gui.trunkline.fax.state." + fax.state(),
                    "Failed: " + fax.state()), ok ? Theme.GOOD : fax.state().equals("sending") ? Theme.MUTED : Theme.BAD);
            brief(card, Component.literal(FaxPageScreen.time(fax.at())), Theme.MUTED);
            body.child(card);
        }
    }

    private void setup() {
        if (!view.manage()) {
            line(body, say("owner_only"), Theme.MUTED);
            return;
        }
        // By hand, with no number yet, the five boxes leave no room for these.
        if (!advanced || !view.number().isEmpty()) {
            var options = Ui.row();
            options.gap(2);
            options.child(button("auto-print", say(view.autoPrint() ? "auto_on" : "auto_off"), Btn.Style.NORMAL,
                    () -> send(new FaxAction.AutoPrint(!view.autoPrint()))));
            options.child(button("computers", say("computers"), Btn.Style.NORMAL, () -> open("computers")));
            // Narrow, the two words do not fit side by side.
            if (imageWidth < WIDE) options.children().stream().toList().forEach(each -> {
                options.removeChild(each);
                each.horizontalSizing(Sizing.fill(100));
                body.child(each);
            });
            else body.child(options);
        }
        if (view.number().isEmpty()) {
            // By hand there are five boxes, which is all the room there is.
            if (!advanced) {
                line(body, say("get_number_help"), Theme.MUTED);
                if (view.signup().equals("pending")) {
                    line(body, say("asking"), Theme.WARN);
                } else if (!view.signup().isEmpty()) {
                    line(body, Component.translatableWithFallback("gui.trunkline.fax.error." + view.signup(),
                            "Failed: " + view.signup()), Theme.BAD);
                }
            }
            body.child(input("exchange", 128, "exchange_hint").component());
            if (advanced) {
                body.child(input("number", 32, "number_hint").component());
                body.child(input("domain", 128, "domain_hint").component());
                body.child(input("account", 32, "account_hint").component());
                body.child(input("password", 128, "password_hint").component());
            }
            body.child(button("advanced", say("by_hand"), Btn.Style.GHOST, () -> {
                advanced = !advanced;
                rebuild();
            }).selected(advanced));
            if (advanced) {
                mainWithReset("set-number", say("save"), Icon.PHONE, () -> send(new FaxAction.SetNumber(
                        field("number"), field("domain"), field("exchange"), field("account"), field("password"))));
                return;
            }
            mainWithReset("sign-up", say("get_number"), Icon.PHONE, () -> send(new FaxAction.SignUp(field("exchange"))));
        } else {
            line(body, say("your_number", Component.literal(view.number())), Theme.TEXT);
            line(body, say("line." + view.line()), view.line().equals("online") ? Theme.GOOD : Theme.WARN);
            body.child(wide("known-only", say(view.knownOnly() ? "known_on" : "known_off"), Btn.Style.NORMAL,
                    () -> send(new FaxAction.KnownOnly(!view.knownOnly()))));
            body.child(wide("remove-number", say("remove_number"), Btn.Style.DANGER,
                    () -> send(new FaxAction.RemoveNumber())));
        }
        if (view.passwordSet()) {
            body.child(wide("lock-now", Theme.t("locked.lock_now"), Btn.Style.NORMAL,
                    () -> send(new FaxAction.LockNow())));
        }
        if (!view.blocked().isEmpty()) {
            body.child(wide("blocked-open", say("blocked_open"), Btn.Style.NORMAL, () -> open("blocked")));
        }
        // With a number there is no main button, so Reset has the place at the bottom to itself.
        if (!view.number().isEmpty()) {
            var reset = Ui.button("reset-device", DeviceReset.label(), Icon.RESET, Btn.Style.DANGER, ACCENT,
                    () -> open("reset"));
            reset.horizontalSizing(Sizing.fill(100));
            footer.child(reset);
        }
    }

    /** One computer to a page, so that the list never needs a scroll bar. */
    private void computers() {
        var grants = view.grants();
        line(body, say(grants.isEmpty() ? "no_computers" : "computers_help"), Theme.MUTED);
        for (var grant : paged(grants, 1)) {
            line(body, say("computer", grant.computer()), Theme.TEXT);
            var first = Ui.row();
            first.gap(2);
            right(first, grant, DeviceGrants.SEND, "send");
            right(first, grant, DeviceGrants.RECEIVE, "receive");
            body.child(first);
            var second = Ui.row();
            second.gap(2);
            right(second, grant, DeviceGrants.READ, "read");
            right(second, grant, DeviceGrants.ADMIN, "admin");
            body.child(second);
            body.child(button("grant-remove", say("remove_computer"), Btn.Style.DANGER,
                    () -> send(new FaxAction.SetGrant(grant.computer(), 0))));
        }
        body.child(input("computer-id", 9, "computer_hint").component());
        body.child(button("grant-add", say("add_computer"), Btn.Style.NORMAL, () -> {
            var typed = field("computer-id").strip();
            if (!typed.matches("[0-9]{1,9}")) return;
            int id = Integer.parseInt(typed);
            if (grants.stream().noneMatch(g -> g.computer() == id)) {
                send(new FaxAction.SetGrant(id, DeviceGrants.RECEIVE));
            }
        }));
        main("computers-done", say("done"), Icon.BACK, () -> open(""));
    }

    private void right(FlowLayout row, FaxView.Grant grant, int bit, String name) {
        row.child(button("grant-" + name, say("right." + name), Btn.Style.NORMAL,
                () -> send(new FaxAction.SetGrant(grant.computer(), grant.mask() ^ bit)))
                .selected((grant.mask() & bit) != 0));
    }
}
