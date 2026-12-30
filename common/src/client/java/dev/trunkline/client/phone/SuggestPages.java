package dev.trunkline.client.phone;

import dev.trunkline.client.ui.Btn;
import dev.trunkline.client.ui.Icon;
import dev.trunkline.client.ui.Theme;
import dev.trunkline.client.ui.Txt;
import dev.trunkline.mod.gui.phone.PhoneAction;
import dev.trunkline.mod.gui.phone.page.PageAction;
import dev.trunkline.mod.gui.phone.page.SuggestAction;
import dev.trunkline.mod.gui.phone.page.SuggestView;
import io.wispforest.owo.ui.container.FlowLayout;
import java.util.List;
import java.util.Map;
import net.minecraft.network.chat.Component;

/**
 * What the network and the server suggest, on the browser's start page and in Settings (page "suggest"), and the
 * homepage the holder chose. Nothing is used until it is tapped.
 */
final class SuggestPages {
    private static final String HOME = "home-url";

    private final CellScreen screen;
    private final Map<String, String> form;

    SuggestPages(CellScreen screen, Map<String, String> form) {
        this.screen = screen;
        this.form = form;
    }

    private static Component say(String key, Object... args) {
        return PhoneShell.say("suggest." + key, args);
    }

    private static Component lit(String text) {
        return PhoneShell.lit(text);
    }

    SuggestView view() {
        var out = PageViews.of(screen.view().phone()).suggest;
        return out == null ? SuggestView.EMPTY : out;
    }

    private record Suggestion(String kind, String value) {
    }

    private static List<Suggestion> suggestions(SuggestView view) {
        return List.of(new Suggestion("home", view.home()), new Suggestion("directory", view.directory()),
                new Suggestion("search", view.search()), new Suggestion("server", view.serverSearch())).stream()
                .filter(s -> !s.value().isEmpty()).toList();
    }

    private void open(String url) {
        if (!screen.pageName().equals("web")) screen.go("web", "");
        screen.send(new PhoneAction.Navigate(url));
    }

    /** The chosen homepage, at the top of the start page. */
    void homeButton(FlowLayout body) {
        var chosen = view().chosenHome();
        if (chosen.isEmpty()) return;
        body.child(screen.button("web-home", say("home.open", lit(chosen)), Icon.HOME, Btn.Style.PRIMARY,
                () -> open(chosen)));
    }

    /** Each suggestion with "Use" and "Dismiss"; nothing when there is none. */
    void rows(FlowLayout body) {
        var suggestions = suggestions(view());
        if (suggestions.isEmpty()) return;
        body.child(Txt.line(say("title"), Theme.MUTED));
        for (var suggestion : suggestions) {
            var kind = suggestion.kind();
            var card = PhoneShell.card();
            // A homepage or a directory can be looked at first; a search engine is only chosen.
            boolean page = kind.equals("home") || kind.equals("directory");
            var row = new Parts.Row(lit(suggestion.value()), page ? () -> open(suggestion.value()) : null);
            row.art(Parts.Art.of(Icon.GLOBE), 0xFF44506A).subtitle(say("kind." + kind)).plain();
            row.id("suggested-" + kind);
            card.child(row);
            card.child(PhoneShell.columns(
                    screen.button("suggest-dismiss-" + kind, say("dismiss"), null, Btn.Style.NORMAL,
                            () -> screen.pageAct(new PageAction.Suggest(new SuggestAction.Dismiss(kind)), null)),
                    screen.button("suggest-use-" + kind, say("use"), null, Btn.Style.PRIMARY,
                            () -> screen.pageAct(new PageAction.Suggest(new SuggestAction.Use(kind)), null))));
            body.child(card);
        }
    }

    void page(FlowLayout body) {
        if (PageViews.of(screen.view().phone()).suggest == null) {
            body.child(PhoneShell.words(PhoneShell.say("loading"), Theme.MUTED).centred());
            return;
        }
        var view = view();
        body.child(PhoneShell.words(say("explain"), Theme.TEXT));
        screen.reseed(HOME, view.chosenHome());
        var save = screen.big("home-save", Parts.Art.of(Icon.CHECK), PhoneShell.say("save"), PhoneShell.GREEN,
                this::save);
        screen.field(body, HOME, say("home"), say("home.tip"), form, 256, say("home.hint"),
                typed -> save.enabled(PageText.homepage(typed)));
        save.enabled(PageText.homepage(form.getOrDefault(HOME, "")));
        if (!view.chosenHome().isEmpty()) {
            body.child(screen.button("home-remove", say("home.remove"), Icon.TRASH, Btn.Style.DANGER,
                    () -> screen.pageAct(new PageAction.Suggest(new SuggestAction.SetHome("")), () -> {
                        form.put(HOME, "");
                        screen.saved(HOME, "");
                        screen.rebuildBody();
                    })));
        }
        var search = new Parts.Row(say("search"), () -> screen.go("search", ""));
        search.art(Parts.Art.of(Icon.GLOBE), 0xFF6B63C9).subtitle(view.chosenSearch().isEmpty()
                ? say("search.none") : lit(view.chosenSearch()));
        search.id("suggest-search");
        body.child(search);
        rows(body);
        if (suggestions(view).isEmpty()) body.child(PhoneShell.words(say("none"), Theme.MUTED));
        screen.pin(save);
    }

    void save() {
        var url = form.getOrDefault(HOME, "").strip();
        if (!PageText.homepage(url)) return;
        screen.pageAct(new PageAction.Suggest(new SuggestAction.SetHome(url)), () -> {
            screen.saved(HOME, form.getOrDefault(HOME, ""));
            screen.pop();
        });
    }
}
