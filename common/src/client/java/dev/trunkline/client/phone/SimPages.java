package dev.trunkline.client.phone;

import dev.trunkline.client.ui.Btn;
import dev.trunkline.client.ui.Icon;
import dev.trunkline.client.ui.Theme;
import dev.trunkline.mod.gui.phone.page.AppsAction;
import dev.trunkline.mod.gui.phone.page.PageAction;
import dev.trunkline.mod.gui.phone.page.SimAction;
import dev.trunkline.mod.gui.phone.page.SimView;
import io.wispforest.owo.ui.container.FlowLayout;
import java.util.Map;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.network.chat.Component;

/** The SIM card (page "sim"): put one in, take it out, move the number onto it, or activate it with a code. */
final class SimPages {
    private static final String EXCHANGE = "sim-exchange";
    private static final String CODE = "sim-code";

    private final CellScreen screen;
    private final Map<String, String> form;

    SimPages(CellScreen screen, Map<String, String> form) {
        this.screen = screen;
        this.form = form;
    }

    private static Component say(String key, Object... args) {
        return PhoneShell.say("sim." + key, args);
    }

    private static Component lit(String text) {
        return PhoneShell.lit(text);
    }

    SimView view() {
        var out = PageViews.of(screen.view().phone()).sim;
        return out == null ? SimView.EMPTY : out;
    }

    boolean arrived() {
        return PageViews.of(screen.view().phone()).sim != null;
    }

    /** What the settings list says about it. */
    Component summary() {
        if (!arrived()) return say("summary.unknown");
        var view = view();
        if (!view.inserted()) return say("summary.none");
        return view.number().isEmpty() ? say("state." + known(view.state())) : lit(view.number());
    }

    private static String known(String state) {
        return switch (state) {
            case "blank", "active", "replaced", "offline" -> state;
            default -> "none";
        };
    }

    private void act(SimAction action) {
        screen.pageAct(new PageAction.Sim(action), null);
    }

    private static Component problem(String code) {
        var key = "gui.trunkline.cell.sim.error." + code;
        return I18n.exists(key) ? Component.translatable(key) : say("error.other", lit(code.replace('_', ' ')));
    }

    void page(FlowLayout body) {
        if (!arrived()) {
            body.child(PhoneShell.words(PhoneShell.say("loading"), Theme.MUTED).centred());
            return;
        }
        var view = view();
        if (view.hello()) {
            hello(body, view);
            return;
        }
        if (!view.inserted()) {
            var card = PhoneShell.card();
            card.child(PhoneShell.words(say("explain"), Theme.TEXT));
            card.child(PhoneShell.words(say(view.hasSimItem() ? "have" : "none"), Theme.MUTED));
            body.child(card);
            problemLine(view);
            var insert = screen.big("sim-insert", Parts.Art.of(PixelIcons.SIM), say("insert"), PhoneShell.GREEN,
                    () -> act(new SimAction.Insert()));
            insert.enabled(view.hasSimItem());
            screen.pin(insert);
            return;
        }
        var state = known(view.state());
        var card = PhoneShell.card();
        int colour = state.equals("active") ? Theme.GOOD : state.equals("replaced") ? Theme.BAD : Theme.WARN;
        var head = PhoneShell.words(say("state." + state), colour).centred();
        head.id("sim-state");
        card.child(head);
        if (!view.number().isEmpty()) card.child(new Parts.Live(() -> lit(view.number()), () -> Theme.TEXT, 2));
        if (!view.domain().isEmpty()) {
            card.child(PhoneShell.words(say("domain", lit(view.domain())), Theme.MUTED).centred());
        }
        body.child(card);
        if (state.equals("offline")) body.child(PhoneShell.words(say("offline", lit(view.domain())), Theme.WARN));
        if (state.equals("replaced")) body.child(PhoneShell.words(say("replaced"), Theme.WARN));
        boolean blank = state.equals("blank");
        var eject = screen.big("sim-eject", Parts.Art.of(Icon.CLOSE), say("eject"), PhoneShell.RED,
                () -> screen.confirm(say("eject.confirm"), say("eject"), () -> act(new SimAction.Eject())));
        if (!blank && !state.equals("replaced")) {
            problemLine(view);
            screen.pin(eject);
            return;
        }
        if (blank) {
            if (!view.builtinNumber().isEmpty()) {
                body.child(PhoneShell.words(say("move.explain", lit(view.builtinNumber())), Theme.TEXT));
                body.child(screen.button("sim-move", say("move"), Icon.COPY, Btn.Style.PRIMARY,
                        () -> screen.confirm(say("move.confirm", lit(view.builtinNumber())), say("move"),
                                () -> act(new SimAction.Move()))));
            } else if (screen.view().number().isEmpty()) {
                body.child(screen.button("sim-getnumber", say("getnumber"), Icon.PLUS, Btn.Style.PRIMARY,
                        () -> screen.go("getnumber", "")));
            }
        }
        body.child(PhoneShell.words(say("activate.explain"), Theme.MUTED));
        var activate = screen.big("sim-activate", Parts.Art.of(Icon.CHECK), say("activate"), PhoneShell.GREEN,
                this::activate);
        var exchange = view.exchange().isEmpty() ? screen.view().carrier() : view.exchange();
        form.putIfAbsent(EXCHANGE, exchange);
        screen.field(body, EXCHANGE, say("exchange"), say("exchange.tip"), form, 128, say("exchange.hint"),
                typed -> activate.enabled(ready()));
        screen.field(body, CODE, say("code"), say("code.tip"), form, 32, say("code.hint"),
                typed -> activate.enabled(ready()));
        screen.secret(CODE);
        activate.enabled(ready());
        problemLine(view);
        screen.pin(PhoneShell.columns(eject, activate));
    }

    /** What the card set up, on one page without scrolling. */
    private void hello(FlowLayout body, SimView view) {
        var card = PhoneShell.card();
        var head = PhoneShell.words(view.name().isEmpty() ? say("hello") : say("hello.named", lit(view.name())),
                Theme.TEXT).centred();
        head.id("sim-hello");
        card.child(head);
        card.child(PhoneShell.words(say("hello.number", lit(view.number())), Theme.GOOD).centred());
        body.child(card);
        if (!view.wifi().isEmpty()) {
            body.child(PhoneShell.words(say("hello.wifi", lit(String.join(", ", view.wifi()))), Theme.MUTED));
        }
        if (!view.home().isEmpty()) body.child(PhoneShell.words(say("hello.home", lit(view.home())), Theme.MUTED));
        if (!view.contacts().isEmpty()) {
            body.child(PhoneShell.words(say("hello.contacts", lit(String.join(", ", view.contacts()))),
                    Theme.MUTED));
        }
        if (view.waiting()) body.child(PhoneShell.words(say("hello.waiting"), Theme.WARN));
        var offered = screen.apps().view().sim();
        for (var offer : offered) {
            var card2 = PhoneShell.card();
            card2.child(PhoneShell.words(lit(offer.name().isEmpty() ? offer.host()
                    : offer.name() + " (" + offer.host() + ")"), Theme.TEXT));
            card2.child(PhoneShell.words(offer.name().isEmpty() ? say("hello.app.waiting") : AppPages.asked(offer),
                    Theme.MUTED));
            body.child(card2);
        }
        if (offered.stream().anyMatch(o -> !o.name().isEmpty())) {
            body.child(screen.button("sim-install", say("hello.install"), Icon.PLUS, Btn.Style.PRIMARY,
                    () -> screen.pageAct(new PageAction.Apps(new AppsAction.TakeSim()), null)));
        }
        problemLine(view);
        screen.pin(screen.big("sim-done", Parts.Art.of(Icon.CHECK), say("hello.done"), PhoneShell.GREEN,
                () -> {
                    act(new SimAction.Done());
                    screen.home();
                }));
    }

    private void problemLine(SimView view) {
        if (!view.problem().isEmpty()) screen.alert(problem(view.problem())).id("sim-problem");
    }

    private boolean ready() {
        return !form.getOrDefault(EXCHANGE, "").isBlank() && !PageText.code(form.getOrDefault(CODE, "")).isEmpty();
    }

    void activate() {
        if (!ready()) return;
        screen.pageAct(new PageAction.Sim(new SimAction.Activate(form.getOrDefault(EXCHANGE, "").strip(),
                PageText.code(form.getOrDefault(CODE, "")))), () -> {
                    form.remove(CODE);
                    screen.rebuildBody();
                });
    }
}
