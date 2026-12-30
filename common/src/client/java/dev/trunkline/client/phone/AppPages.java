package dev.trunkline.client.phone;

import dev.trunkline.client.ui.Btn;
import dev.trunkline.client.ui.Icon;
import dev.trunkline.client.ui.Theme;
import dev.trunkline.client.ui.Toggle;
import dev.trunkline.client.ui.Txt;
import dev.trunkline.mod.gui.phone.page.AppsAction;
import dev.trunkline.mod.gui.phone.page.AppsView;
import dev.trunkline.mod.gui.phone.page.PageAction;
import io.wispforest.owo.ui.container.Containers;
import io.wispforest.owo.ui.container.FlowLayout;
import io.wispforest.owo.ui.core.Sizing;
import java.util.function.Consumer;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.network.chat.Component;

/**
 * Web apps: the list with its notices (page "apps"), one app's settings (page "app", argument its id), the sheet
 * which asks before one is installed, and their icons on the home screen.
 */
final class AppPages {
    private final CellScreen screen;
    /** The offer whose sheet has been shown, so that it opens by itself only once. */
    private String shownOffer = "";
    /** An install was asked for and its answer is not here yet. */
    private boolean looking;

    AppPages(CellScreen screen) {
        this.screen = screen;
    }

    private static Component say(String key, Object... args) {
        return PhoneShell.say("apps." + key, args);
    }

    private static Component lit(String text) {
        return PhoneShell.lit(text);
    }

    AppsView view() {
        var out = PageViews.of(screen.view().phone()).apps;
        return out == null ? AppsView.EMPTY : out;
    }

    private boolean known() {
        return PageViews.of(screen.view().phone()).apps != null;
    }

    AppsView.App app(String id) {
        return view().apps().stream().filter(a -> a.id().equals(id)).findFirst().orElse(null);
    }

    /** Whether the app of a kept page has been removed since. Unknown while nothing arrived. */
    boolean gone(String id) {
        return known() && app(id) == null;
    }

    private void act(AppsAction action) {
        screen.pageAct(new PageAction.Apps(action), null);
    }

    private void act(AppsAction action, Runnable done) {
        screen.pageAct(new PageAction.Apps(action), done);
    }

    /** Asks the secure page on screen for its app; the answer comes back as the offer. */
    void look(String page) {
        look(page, "", "");
    }

    /** As {@link #look(String)}, for the app a link on a store's page names and where to return to after. */
    void look(String page, String app, String then) {
        shownOffer = "";
        looking = true;
        act(new AppsAction.Look(page, app, then));
    }

    /** The Apps page always says what went wrong; a failed install is also said on the web page it was asked on. */
    void arrived() {
        if (looking) {
            var problem = view().problem();
            boolean offered = !view().offer().host().isEmpty();
            if (offered || !problem.isEmpty() && !problem.startsWith("Looking at ")) {
                looking = false;
                if (!offered && screen.pageName().equals("web")) screen.toast(problem(problem), false, null);
            }
        }
        offer();
    }

    /** A {@code trunkline:notify} link: ties this phone's notices to the account the page is signed in to. */
    void link(String page, String code, String host) {
        screen.confirmNeutral(say("link.confirm", lit(host)), say("link.yes"),
                () -> act(new AppsAction.Link(page, code)));
    }

    /** Opens the install sheet by itself, once per offer, where the offer was asked for. */
    void offer() {
        var offer = view().offer();
        if (offer.host().isEmpty()) {
            shownOffer = "";
            return;
        }
        var key = offer.host() + " " + offer.name();
        var page = screen.pageName();
        if (key.equals(shownOffer) || screen.sheetOpen() || screen.dirty()
                || !page.equals("web") && !page.equals("apps")) {
            return;
        }
        shownOffer = key;
        sheet(offer);
    }

    private void sheet(AppsView.Offer offer) {
        var now = view().apps().stream().filter(a -> a.host().equals(offer.host())).findFirst().orElse(null);
        boolean[] notify = { now != null && now.notices() };
        int[] allow = { offer.asks() };
        screen.sheet(box -> {
            box.child(PhoneShell.words(say(offer.installed() ? "installed.title" : "offer.title"), Theme.MUTED)
                    .centred());
            // The host the certificate proved, in the phone's own words; large where the text fits.
            var host = lit(offer.host());
            if (Parts.font().width(host) * 2 <= screen.screenColumn().width() - 16) {
                box.child(new Parts.Live(() -> host, () -> Theme.GOOD, 2).id("offer-host"));
            } else {
                var line = PhoneShell.words(host, Theme.GOOD).centred();
                line.id("offer-host");
                box.child(line);
            }
            var art = Parts.icon(offer.icon());
            if (art != null) box.child(new Parts.AppIcon(art, colour(offer.name()), lit(offer.name()), () -> 0, () -> {
            }));
            else box.child(PhoneShell.words(lit(offer.name()), Theme.TEXT).centred());
            if (!offer.from().isEmpty() && !offer.from().equals(offer.host())) {
                var from = PhoneShell.words(say("offer.from", lit(offer.from())), Theme.MUTED).centred();
                from.id("offer-from");
                box.child(from);
            }
            box.child(PhoneShell.words(say("offer.text"), Theme.MUTED));
            for (int i = 0; i < PERMISSIONS.length; i++) {
                int bit = 1 << i;
                if ((offer.asks() & bit) == 0) continue;
                box.child(toggle("offer-" + PERMISSIONS[i], permission(i), true,
                        on -> allow[0] = on ? allow[0] | bit : allow[0] & ~bit));
            }
            if (offer.wantsNotify()) {
                box.child(toggle("offer-notify", say("offer.notify"), notify[0], on -> notify[0] = on));
            }
            var no = screen.button("offer-no", say("offer.no"), null, Btn.Style.NORMAL, () -> {
                screen.closeSheet();
                act(new AppsAction.Dismiss());
            });
            var yes = screen.big("offer-yes", Parts.Art.of(Icon.CHECK), say(offer.installed() ? "offer.update" : "offer.yes"), PhoneShell.GREEN, () -> {
                screen.closeSheet();
                act(new AppsAction.Take(offer.host(), notify[0], allow[0]),
                        () -> screen.toast(say("installed", lit(offer.name())), true, null));
            });
            // The sheet opens by itself: a key already on its way must not install anything.
            box.child(PhoneShell.columns(no, yes.clickOnly()));
        });
    }

    private static FlowLayout toggle(String id, Component label, boolean on, Consumer<Boolean> changed) {
        var row = PhoneShell.line();
        var toggle = new Toggle(on, PhoneShell.ACCENT, changed::accept);
        toggle.id(id);
        row.child(toggle);
        var words = Containers.verticalFlow(Sizing.expand(), Sizing.content());
        words.child(PhoneShell.words(label, Theme.TEXT));
        row.child(words);
        return row;
    }

    /** The home screen's tile of an installed app. */
    Parts.AppIcon tile(AppsView.App app) {
        var art = Parts.icon(app.icon());
        var out = new Parts.AppIcon(art != null ? art : letter(app.name()), colour(app.name()), lit(app.name()),
                () -> {
                    var now = app(app.id());
                    return now == null ? 0 : now.unread();
                }, () -> open(app));
        out.id("webapp-" + app.id());
        out.tooltip(lit(app.name() + " - " + app.host()));
        return out;
    }

    private static int colour(String name) {
        return Look.colour(name);
    }

    /** An app without a picture shows the first letter of its name. */
    private static Parts.Art letter(String name) {
        if (name.isEmpty()) return Parts.Art.of(PixelIcons.APPS);
        var first = name.substring(0, name.offsetByCodePoints(0, 1)).toUpperCase(java.util.Locale.ROOT);
        return (g, x, y, colour) -> g.drawString(Parts.font(), first, x + 6 - Parts.font().width(first) / 2, y + 2,
                colour, false);
    }

    /** Opens the app chosen for calls or for texts; false if none is chosen. */
    boolean openDefault(boolean calls) {
        var chosen = view().apps().stream().filter(a -> calls ? a.calls() : a.texts()).findFirst().orElse(null);
        if (chosen == null) return false;
        open(chosen);
        return true;
    }

    boolean hasDefault(boolean calls) {
        return view().apps().stream().anyMatch(a -> calls ? a.calls() : a.texts());
    }

    private static final String[] PERMISSIONS = { "calls", "texts", "contacts" };

    /** What a permission lets an app do, in plain words. */
    private static Component permission(int at) {
        return say("permission." + PERMISSIONS[at]);
    }

    /** "Make calls and see them, read and send texts". */
    static Component asked(AppsView.Offer offer) {
        var words = new java.util.ArrayList<String>();
        for (int i = 0; i < PERMISSIONS.length; i++) {
            if ((offer.asks() & 1 << i) != 0) words.add(permission(i).getString());
        }
        if (offer.wantsNotify()) words.add(say("permission.notices").getString());
        return words.isEmpty() ? say("permission.none") : lit(String.join("; ", words));
    }

    private void open(AppsView.App app) {
        // A new owner needs a new install: the app's own page says so.
        if (app.newOwner()) screen.go("app", app.id());
        else act(new AppsAction.Open(app.id()), () -> screen.go("web", ""));
    }

    private Parts.Row appRow(AppsView.App app) {
        var row = new Parts.Row(lit(app.name()), () -> open(app));
        var art = Parts.icon(app.icon());
        if (art != null) row.art(art, colour(app.name()));
        else row.initial(app.name());
        row.subtitle(app.newOwner() ? say("new_owner.short")
                : app.muted() ? say("muted", lit(app.host())) : lit(app.host()),
                app.newOwner() ? Theme.WARN : Theme.MUTED);
        row.badge(app.unread());
        row.id("installed-" + app.id());
        return row;
    }

    private static Component problem(String code) {
        var key = "gui.trunkline.cell.apps.error." + code;
        return I18n.exists(key) ? Component.translatable(key) : say("error.other", lit(code.replace('_', ' ')));
    }

    void listPage(FlowLayout body) {
        var view = view();
        if (!known()) {
            body.child(PhoneShell.words(PhoneShell.say("loading"), Theme.MUTED).centred());
            return;
        }
        if (!view.problem().isEmpty()) screen.alert(problem(view.problem())).id("apps-problem");
        var offer = view.offer();
        if (!offer.host().isEmpty()) {
            var row = new Parts.Row(say("offer.row", lit(offer.name())), () -> {
                shownOffer = "";
                offer();
            });
            row.art(Parts.Art.of(Icon.PLUS), PhoneShell.GREEN).subtitle(lit(offer.host()));
            row.id("apps-offer");
            body.child(row);
        }
        if (!view.notices().isEmpty()) {
            body.child(Txt.line(say("notices"), Theme.MUTED));
            for (var notice : view.notices()) body.child(notice(notice));
            screen.pin(screen.button("notices-clear", say("notices.clear"), Icon.TRASH, Btn.Style.DANGER,
                    () -> screen.confirm(say("notices.clear.confirm"), say("notices.clear"),
                            () -> act(new AppsAction.ClearNotice(0)))));
        } else if (view.unread() > 0) {
            body.child(PhoneShell.words(PhoneShell.say("loading"), Theme.MUTED).centred());
        }
        body.child(Txt.line(say("installed.title"), Theme.MUTED));
        if (view.apps().isEmpty()) {
            body.child(PhoneShell.empty(Icon.PLUS, say("none"), say("none.tip")));
            return;
        }
        for (var app : view.apps()) {
            var line = PhoneShell.line();
            var holder = Containers.verticalFlow(Sizing.expand(), Sizing.content());
            holder.child(appRow(app));
            line.child(holder);
            line.child(screen.mini("manage-" + app.id(), Parts.Art.of(Icon.GEAR), say("manage"),
                    () -> screen.go("app", app.id())));
            body.child(line);
        }
    }

    private FlowLayout notice(AppsView.Notice notice) {
        var app = app(notice.app());
        var card = PhoneShell.card();
        var line = PhoneShell.line();
        var holder = Containers.verticalFlow(Sizing.expand(), Sizing.content());
        var row = new Parts.Row(lit(notice.title()),
                () -> act(new AppsAction.OpenNotice(notice.key()), () -> screen.go("web", "")));
        var art = app == null ? null : Parts.icon(app.icon());
        if (art != null) row.art(art, colour(app.name()));
        else row.initial(app == null ? "" : app.name());
        // The time is in milliseconds; a smaller number can only be seconds.
        long at = notice.at() > 100_000_000_000L ? notice.at() / 1000 : notice.at();
        row.subtitle(app == null ? Component.empty() : lit(app.name())).side(PhoneShell.when(at));
        row.id("notice-" + notice.key());
        holder.child(row);
        line.child(holder);
        line.child(screen.mini("notice-clear-" + notice.key(), Parts.Art.of(Icon.CLOSE), say("notices.one"),
                () -> act(new AppsAction.ClearNotice(notice.key()))));
        card.child(line);
        if (!notice.body().isEmpty()) card.child(PhoneShell.words(lit(notice.body()), Theme.TEXT));
        return card;
    }

    /** The title of the page of one app. */
    Component title(String id) {
        var app = app(id);
        return app == null ? PhoneShell.say("title.apps") : lit(app.name());
    }

    void appPage(FlowLayout body, String id) {
        var app = app(id);
        if (app == null) {
            body.child(PhoneShell.words(known() ? say("gone") : PhoneShell.say("loading"), Theme.MUTED).centred());
            return;
        }
        if (!view().problem().isEmpty()) screen.alert(problem(view().problem())).id("apps-problem");
        var card = PhoneShell.card();
        card.child(new Parts.Live(() -> lit(app.name()), () -> Theme.TEXT, 2));
        var host = PhoneShell.words(say("from", lit(app.host())), Theme.GOOD).centred();
        host.id("app-host");
        card.child(host);
        body.child(card);
        var remove = screen.big("app-remove", Parts.Art.of(Icon.TRASH), say("remove"), PhoneShell.RED,
                () -> screen.confirm(say("remove.confirm", lit(app.name())), say("remove"),
                        () -> act(new AppsAction.Remove(app.id()), screen::pop)));
        if (app.newOwner()) {
            body.child(PhoneShell.words(say("new_owner"), Theme.WARN));
            screen.pin(remove);
            return;
        }
        body.child(toggle("app-notify", say("notify"), app.notices(),
                on -> act(new AppsAction.Set(app.id(), on, app.muted()))));
        if (app.notices()) {
            body.child(toggle("app-mute", say("mute"), app.muted(),
                    on -> act(new AppsAction.Set(app.id(), true, on))));
        }
        for (int i = 0; i < PERMISSIONS.length; i++) {
            int bit = 1 << i;
            if ((app.asks() & bit) == 0) continue;
            body.child(toggle("app-" + PERMISSIONS[i], permission(i), (app.allowed() & bit) != 0,
                    on -> act(new AppsAction.Allow(app.id(), bit, on))));
        }
        if ((app.asks() & 1) != 0) {
            body.child(toggle("app-default-calls", say("default.calls"), app.calls(),
                    on -> act(new AppsAction.Default(app.id(), "calls", on))));
        }
        if ((app.asks() & 2) != 0) {
            body.child(toggle("app-default-texts", say("default.texts"), app.texts(),
                    on -> act(new AppsAction.Default(app.id(), "texts", on))));
        }
        var open = screen.big("app-open", Parts.Art.of(Icon.GLOBE), say("open"), PhoneShell.GREEN,
                () -> open(app));
        screen.pin(PhoneShell.columns(remove, open));
    }
}
