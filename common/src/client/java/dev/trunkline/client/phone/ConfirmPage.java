package dev.trunkline.client.phone;

import dev.trunkline.client.ui.Btn;
import dev.trunkline.client.ui.Theme;
import dev.trunkline.client.ui.Txt;
import dev.trunkline.mod.gui.phone.PhoneAction;
import dev.trunkline.mod.gui.phone.PhoneView;
import io.wispforest.owo.ui.base.BaseComponent;
import io.wispforest.owo.ui.container.Containers;
import io.wispforest.owo.ui.container.FlowLayout;
import io.wispforest.owo.ui.core.Insets;
import io.wispforest.owo.ui.core.OwoUIDrawContext;
import io.wispforest.owo.ui.core.Sizing;
import io.wispforest.owo.ui.core.Surface;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.network.chat.Component;

/**
 * The page which asks the holder to confirm an app's text with the app's key (page "confirm", argument the
 * request's id). Drawn by the phone alone, in a colour no page of a site can give its own words.
 */
final class ConfirmPage {
    /** Covers the status bar and the header. */
    static final int COLOUR = 0xFF8A5A00;
    /** The sheet cannot be confirmed before it has been on screen this long. */
    private static final long READ_MILLIS = 1000;

    private final CellScreen screen;
    private String id = "";
    /** The server has told of this request; if it stops, it was closed. */
    private boolean known;
    /** The end of the text has been on screen. */
    private boolean read;
    /** When the text first came on screen, or 0. */
    private long since;
    /** Why the last answer was refused: a message key, or "". */
    private String problem = "";
    private Parts.Hold hold;

    ConfirmPage(CellScreen screen) {
        this.screen = screen;
    }

    private static Component say(String key, Object... args) {
        return PhoneShell.say("confirm." + key, args);
    }

    private PhoneView.ConfirmRow asked() {
        var row = screen.view().confirm();
        return row.id().equals(id) ? row : PhoneView.ConfirmRow.NONE;
    }

    void entered(String request) {
        id = request;
        known = read = false;
        since = 0;
        problem = "";
        hold = null;
    }

    void header(FlowLayout header) {
        header.child(new Title());
    }

    /** The app and its full domain, from the phone's record of the app; never from the site's reply. */
    void subheader(FlowLayout subheader) {
        var row = asked();
        if (row.domain().isEmpty()) return;
        var box = Containers.verticalFlow(Sizing.fill(100), Sizing.content());
        box.surface(Surface.flat(COLOUR));
        box.padding(Insets.of(2));
        box.child(PhoneShell.words(PhoneShell.lit(row.name()), 0xFFFFFFFF).centred());
        var domain = PhoneShell.words(PhoneShell.lit(row.domain()), 0xFFFFFFFF).centred();
        domain.id("confirm-domain");
        box.child(domain);
        subheader.child(box);
        subheader.surface(Surface.flat(COLOUR));
    }

    Object key() {
        return java.util.List.of(id, asked().timeless(), problem);
    }

    void body(FlowLayout body) {
        hold = null;
        var row = asked();
        known |= !row.state().isEmpty();
        if (!problem.isEmpty()) screen.alert(PhoneShell.message(problem)).id("confirm-problem");
        switch (row.state()) {
            case "ready" -> ready(body, row);
            case "sending" -> line(body, say("sending"), Theme.WARN);
            case "failed" -> {
                line(body, failure(row.code()), Theme.BAD);
                close();
            }
            case "done" -> {
            }
            default -> {
                line(body, say(row.state().isEmpty() && known ? "closed" : "loading"), Theme.MUTED);
                close();
            }
        }
    }

    private void ready(FlowLayout body, PhoneView.ConfirmRow row) {
        if (since == 0) since = System.currentTimeMillis();
        var card = PhoneShell.card();
        var text = PhoneShell.words(PhoneShell.lit(row.text()), Theme.TEXT);
        text.id("confirm-text");
        card.child(text);
        body.child(card);
        screen.pin(new Parts.Live(() -> read ? Component.empty() : say("read"), () -> Theme.MUTED, 1));
        hold = new Parts.Hold(say("hold"), () -> yes(row.pin()));
        hold.id("confirm-yes");
        hold.enabled(read);
        var no = screen.button("confirm-no", Theme.t("cancel"), null, Btn.Style.NORMAL,
                () -> answer(false, ""));
        // One fixed and one taking the rest: two shares of the width can round to a pixel more than there is.
        var holder = Containers.verticalFlow(Sizing.expand(), Sizing.content());
        holder.child(hold);
        var out = PhoneShell.line();
        var left = Containers.verticalFlow(
                Sizing.fixed(Math.max(46, Parts.font().width(Theme.t("cancel")) + 12)), Sizing.content());
        no.horizontalSizing(Sizing.fill(100));
        no.verticalSizing(Sizing.fixed(22));
        left.child(no);
        out.child(left);
        out.child(holder);
        screen.pin(out);
    }

    /** Once a frame: the button works once the end of the text has been seen and a second has passed. */
    void frame() {
        if (hold == null || read || System.currentTimeMillis() - since < READ_MILLIS || !screen.scrolledToEnd()) {
            return;
        }
        read = true;
        hold.enabled(true);
    }

    private void yes(boolean pin) {
        if (!pin) {
            answer(true, "");
            return;
        }
        var request = id;
        screen.pinSheet(PhoneShell.words(say("pin"), Theme.TEXT), say("yes"), true,
                (typed, failed) -> screen.sendOrElse(new PhoneAction.AnswerConfirm(request, true, typed), null,
                        failed));
    }

    private void answer(boolean yes, String pin) {
        problem = "";
        screen.sendOrElse(new PhoneAction.AnswerConfirm(id, yes, pin), null, key -> {
            problem = key;
            screen.refresh();
        });
    }

    private void close() {
        screen.pin(screen.button("confirm-close", Theme.t("close"), null, Btn.Style.NORMAL, screen::pop));
    }

    private static void line(FlowLayout body, Component text, int colour) {
        body.child(Txt.wrapped(text, colour).centred());
    }

    private static Component failure(String code) {
        var key = "gui.trunkline.cell.confirm.error." + code;
        return I18n.exists(key) ? Component.translatable(key) : say("error.other");
    }

    private static final class Title extends BaseComponent {
        Title() {
            sizing(Sizing.fill(100), Sizing.fill(100));
        }

        @Override
        public void draw(OwoUIDrawContext context, int mouseX, int mouseY, float partialTicks, float delta) {
            var words = say("title");
            var font = Parts.font();
            int left = x + (width - font.width(words) - 16) / 2;
            PixelIcons.LOCK.draw(context, left, y + (height - 12) / 2, 0xFFFFFFFF);
            context.drawString(font, words, left + 16, y + (height - 8) / 2, 0xFFFFFFFF, false);
        }
    }
}
