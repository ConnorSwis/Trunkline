package dev.trunkline.client.phone;

import dev.trunkline.client.ui.Btn;
import dev.trunkline.client.ui.Icon;
import dev.trunkline.client.ui.Theme;
import dev.trunkline.client.ui.Toggle;
import dev.trunkline.mod.gui.phone.SetupAction;
import dev.trunkline.mod.gui.phone.SetupPackets;
import dev.trunkline.mod.gui.phone.SetupView;
import dev.trunkline.platform.ClientPayloadSink;
import io.wispforest.owo.ui.container.Containers;
import io.wispforest.owo.ui.container.FlowLayout;
import io.wispforest.owo.ui.core.Sizing;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.regex.Pattern;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;

/**
 * "Set up this phone" (page "setup"), the search box of the browser's start page and its setting (page
 * "search").
 */
final class SetupPages {
    private static final Pattern ENGINE = Pattern.compile("(?=.{3,100}$)[a-z0-9-]+(\\.[a-z0-9-]+)+");

    /** What the server last said, by phone id. */
    private static final Map<String, SetupView> VIEWS = new PhoneCache<>();

    private final CellScreen screen;
    private final Map<String, String> form;

    SetupPages(CellScreen screen, Map<String, String> form) {
        this.screen = screen;
        this.form = form;
    }

    static void payloads(ClientPayloadSink sink) {
        sink.on(SetupPackets.State.TYPE, packet -> {
            VIEWS.put(packet.view().phone(), packet.view());
            if (Minecraft.getInstance().screen instanceof CellScreen open
                    && open.view().phone().equals(packet.view().phone())) {
                open.navigate();
            }
        });
    }

    static void forget() {
        VIEWS.clear();
    }

    SetupView view() {
        var phone = screen.view().phone();
        var out = VIEWS.get(phone);
        return out == null ? SetupView.none(phone) : out;
    }

    private void act(SetupAction action, Runnable done) {
        screen.request(seq -> new SetupPackets.Act(screen.view().phone(), seq, action), done, null, null);
    }

    /** The holder tapped the site's link: ask it what there is, then show that. */
    void offered(String page, String code) {
        act(SetupAction.look(page, code), () -> screen.go("setup", ""));
    }

    /** The answer the page on screen was waiting for has been given. */
    void hurry() {
        act(SetupAction.hurry(), null);
    }

    private static Component say(String key, Object... args) {
        return PhoneShell.say("phoneset." + key, args);
    }

    private static Component problem(String code) {
        var key = "gui.trunkline.cell.phoneset.error." + code;
        return net.minecraft.client.resources.language.I18n.exists(key) ? Component.translatable(key)
                : say("error.other");
    }

    // ---- set up this phone ----

    private boolean chosen(String part, boolean standard) {
        return form.getOrDefault("setup-" + part, standard ? "on" : "off").equals("on");
    }

    private void part(FlowLayout into, String part, boolean standard, Component title, Component detail) {
        var row = PhoneShell.line();
        var toggle = new Toggle(chosen(part, standard), PhoneShell.ACCENT, on -> {
            form.put("setup-" + part, on ? "on" : "off");
            screen.rebuildBody();
        });
        toggle.id("setup-" + part);
        row.child(toggle);
        var words = Containers.verticalFlow(Sizing.expand(), Sizing.content());
        words.child(PhoneShell.words(title, Theme.TEXT));
        words.child(PhoneShell.words(detail, Theme.MUTED));
        row.child(words);
        into.child(row);
    }

    void setupPage(FlowLayout body) {
        var view = view();
        switch (view.phase()) {
            case "ready" -> ready(body, view);
            case "looking", "taking" -> body.child(PhoneShell.words(
                    view.phase().equals("looking") ? say("asking", PhoneShell.lit(view.host())) : say("working"),
                    Theme.WARN).centred());
            case "done" -> done(body, view);
            default -> {
                body.child(PhoneShell.words(view.phase().equals("failed") ? problem(view.error()) : say("nothing"),
                        Theme.BAD).centred());
                screen.pin(screen.button("setup-close", Theme.t("close"), null, Btn.Style.NORMAL, screen::pop));
            }
        }
    }

    private void ready(FlowLayout body, SetupView view) {
        var card = PhoneShell.card();
        // The domain the certificate proved, in the phone's own words.
        var from = PhoneShell.words(say("from", PhoneShell.lit(view.host())), Theme.GOOD);
        from.id("setup-host");
        card.child(from);
        card.child(PhoneShell.words(say("add"), Theme.MUTED));
        boolean number = false;
        if (!view.number().isEmpty()) {
            boolean other = !view.replaces().isEmpty() && !view.replaces().equals(view.number());
            part(card, "number", !other, say("number"), other
                    ? say("replaces", PhoneShell.lit(view.number()), PhoneShell.lit(view.replaces()))
                    : PhoneShell.lit(view.number()));
            number = chosen("number", !other);
        }
        body.child(card);
        body.child(PhoneShell.words(say("no_password"), Theme.MUTED));
        if (!view.error().isEmpty()) screen.alert(problem(view.error()));

        var confirm = screen.big("setup-confirm", Parts.Art.of(Icon.CHECK), say("confirm"), PhoneShell.GREEN,
                () -> act(SetupAction.take(), null));
        confirm.enabled(number);
        screen.pin(confirm.clickOnly());
    }

    private void done(FlowLayout body, SetupView view) {
        var card = PhoneShell.card();
        card.child(PhoneShell.words(say("done", PhoneShell.lit(view.domain())), Theme.TEXT));
        result(card, say("number"), view.numberResult());
        body.child(card);
        screen.pin(screen.button("setup-done", PhoneShell.say("done"), Icon.CHECK, Btn.Style.PRIMARY, () -> {
            act(SetupAction.dismiss(), null);
            screen.pop();
        }));
    }

    private static void result(FlowLayout into, Component part, String result) {
        if (result.isEmpty()) return;
        boolean ok = result.equals("ok"), waiting = result.equals("pending");
        var text = part.copy().append(": ").append(say(ok ? "part.ok" : waiting ? "part.pending" : "part.failed"));
        into.child(PhoneShell.words(text, ok ? Theme.GOOD : waiting ? Theme.WARN : Theme.BAD));
    }

    // ---- search ----

    /** The box on the start page; nothing when there is no search engine. */
    void searchBox(FlowLayout body) {
        var engine = view().engine();
        if (engine.isEmpty()) return;
        screen.field(body, "websearch", null, say("search.tip"), form, 100,
                say("search.hint", PhoneShell.lit(engine)), null);
        body.child(screen.button("web-search", say("search"), Icon.GLOBE, Btn.Style.NORMAL, this::search));
    }

    void search() {
        var engine = view().engine();
        var words = form.getOrDefault("websearch", "").strip();
        if (engine.isEmpty() || words.isEmpty()) return;
        screen.send(new dev.trunkline.mod.gui.phone.PhoneAction.Navigate(
                "http://" + engine + "/search?q=" + URLEncoder.encode(words, StandardCharsets.UTF_8)));
    }

    void searchPage(FlowLayout body) {
        var view = view();
        body.child(PhoneShell.words(say("engine.explain"), Theme.TEXT));
        screen.seed("engine", view.chosen());
        var save = screen.big("engine-save", Parts.Art.of(Icon.CHECK), PhoneShell.say("save"), PhoneShell.GREEN,
                this::saveEngine);
        screen.field(body, "engine", say("engine"), null, form, 100, say("engine.hint"),
                typed -> save.enabled(validEngine(typed)));
        body.child(PhoneShell.words(view.suggested().isEmpty() ? say("engine.none")
                : say("engine.server", PhoneShell.lit(view.suggested())), Theme.MUTED));
        save.enabled(validEngine(form.getOrDefault("engine", "")));
        screen.pin(save);
    }

    private static boolean validEngine(String typed) {
        var name = typed.strip().toLowerCase(java.util.Locale.ROOT);
        return name.isEmpty() || ENGINE.matcher(name).matches();
    }

    void saveEngine() {
        var typed = form.getOrDefault("engine", "").strip();
        if (!validEngine(typed)) return;
        act(SetupAction.engine(typed), screen::pop);
    }
}
