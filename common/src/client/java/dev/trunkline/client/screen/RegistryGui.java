package dev.trunkline.client.screen;

import static dev.trunkline.client.ui.Theme.t;

import dev.trunkline.client.ui.DeviceReset;
import dev.trunkline.client.ui.Btn;
import dev.trunkline.client.ui.Dialog;
import dev.trunkline.client.ui.Icon;
import dev.trunkline.client.ui.TextInput;
import dev.trunkline.client.ui.Theme;
import dev.trunkline.client.ui.Txt;
import dev.trunkline.client.ui.Ui;
import dev.trunkline.mod.gui.screen.Health;
import dev.trunkline.mod.gui.services.ServiceAction;
import dev.trunkline.mod.gui.services.ServiceView;
import io.wispforest.owo.ui.container.FlowLayout;
import io.wispforest.owo.ui.core.Sizing;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;

/** The registry node: look a name up, the player's own names, and how to register one. */
public final class RegistryGui extends ServiceGui<ServiceView.Registry> {
    private static final int SEARCH_OVER = 8;
    private static final int RED_UNDER = 7 * 86400;

    private String query;
    private String sent;
    private String filter = "";
    private String name = "";
    private int ticks;
    /** The name whose commands are open under its row, or empty. */
    private String managing = "";

    public RegistryGui(ServiceView.Registry view) {
        super(view, Theme.REGISTRY, "find");
        query = view.query();
        sent = view.query();
    }

    @Override
    public void tick() {
        super.tick();
        // What is typed is looked up a moment later, not once per key.
        if (ticks++ % 6 == 0 && !query.equals(sent)) {
            sent = query;
            send(new ServiceAction.Search(query));
        }
    }

    @Override
    public void show(String next) {
        managing = "";
        super.show(next);
    }

    /** Esc first puts the commands away, then closes the screen. */
    @Override
    public boolean keyPressed(int key, int scan, int modifiers) {
        if (key == GLFW.GLFW_KEY_ESCAPE && dialog() == null && !managing.isEmpty()) {
            managing = "";
            refresh();
            return true;
        }
        return super.keyPressed(key, scan, modifiers);
    }

    @Override
    protected List<Nav> nav() {
        var out = new ArrayList<Nav>();
        out.add(new Nav("find", Icon.SEARCH, t("page.find")));
        out.add(new Nav("mine", Icon.GLOBE, t("page.mine")));
        out.add(new Nav("howto", Icon.PLUS, t("page.howto")));
        out.add(new Nav("providers", Icon.ROUTE, t("page.providers")));
        if (view.manage()) out.add(new Nav("settings", Icon.GEAR, t("page.settings")));
        return out;
    }

    @Override
    protected Component heading() {
        return t("registry.title");
    }

    @Override
    protected Icon deviceIcon() {
        return Icon.GLOBE;
    }

    @Override
    protected Component help(String page) {
        return t("tip.registry." + page);
    }

    private TextInput input(FlowLayout toolbar, String id, Icon icon, String value, Component hint,
            java.util.function.Consumer<String> changed) {
        var row = Ui.row();
        row.child(new dev.trunkline.client.ui.IconView(icon, Theme.MUTED));
        var input = new TextInput(id, value, 64, hint, changed);
        input.box().setTooltip(net.minecraft.client.gui.components.Tooltip.create(t("field." + id + ".tip")));
        var room = Ui.stretch();
        room.child(input.component());
        row.child(room);
        toolbar.child(row);
        return input;
    }

    @Override
    protected void buildToolbar(String page, FlowLayout toolbar) {
        toolbar.child(titleRow(t("page." + page),
                page.equals("settings") && view.manage() ? DeviceReset.button(this, view.pos()) : null));
        if (page.equals("find")) {
            input(toolbar, "lookup", Icon.SEARCH, query, t("registry.find.hint"),
                    value -> query = value.strip().toLowerCase(Locale.ROOT));
        } else if (page.equals("mine") && (view.mine().size() + view.others().size() > SEARCH_OVER
                || !filter.isEmpty())) {
            input(toolbar, "filter", Icon.SEARCH, filter, t("search"), value -> {
                filter = value.strip().toLowerCase(Locale.ROOT);
                refresh();
            });
        } else if (page.equals("howto")) {
            toolbar.child(Txt.wrapped(t("registry.howto.where"), Theme.WARN));
            input(toolbar, "newname", Icon.PENCIL, name, t("registry.howto.hint"), value -> {
                name = value.strip().toLowerCase(Locale.ROOT);
                refresh();
            });
        }
    }

    @Override
    protected void buildBody(String page, FlowLayout body) {
        for (var problem : view.health().problems()) {
            body.child(problem.fix() == Health.Fix.SHOW_HELP ? Ui.problemCard(words(problem.text()), Ui.button(
                    "fix-show_help", t("show_me"), null, Btn.Style.PRIMARY, accent,
                    () -> openHelp(t("registry.connect")))) : Ui.note(Icon.WARN, words(problem.text()), Theme.WARN));
        }
        switch (page) {
            case "mine" -> mine(body);
            case "howto" -> howto(body);
            case "providers" -> providers(body);
            case "settings" -> settings(body);
            default -> find(body);
        }
    }

    // ---- find ----

    private void find(FlowLayout body) {
        if (view.query().isEmpty()) {
            body.child(Ui.emptyState(Icon.SEARCH, t("registry.find.empty"), t("registry.find.help"), null));
            var counts = Ui.row();
            counts.child(count("registry.count.mine", view.mine().size()));
            counts.child(count("registry.count.others", view.others().size()));
            counts.child(count("registry.count.providers", view.providers().size()));
            body.child(counts);
            body.child(Txt.line(t("registry.endings", "." + String.join("  .", view.endings())), Theme.MUTED)
                    .horizontalSizing(Sizing.fill(100)));
            return;
        }
        for (var found : view.found()) {
            var actions = new ArrayList<io.wispforest.owo.ui.core.Component>();
            Component summary;
            int colour;
            Icon icon;
            switch (found.state()) {
                case FREE -> {
                    summary = t("registry.free");
                    colour = Theme.GOOD;
                    icon = Icon.CHECK;
                    var button = Ui.button("use-" + found.name(), t("registry.register"), null, Btn.Style.PRIMARY,
                            accent, () -> {
                                name = found.name();
                                show("howto");
                            });
                    actions.add(button);
                }
                case TAKEN -> {
                    summary = NetScreen.joined(t(found.mine() ? "registry.yours" : "registry.taken"),
                            left(found.seconds()));
                    colour = found.mine() ? Theme.GOOD : Theme.WARN;
                    icon = Icon.LOCK;
                }
                case BAD_ENDING -> {
                    summary = t("registry.bad_ending", "." + String.join(", .", view.endings()));
                    colour = Theme.BAD;
                    icon = Icon.BLOCK;
                }
                default -> {
                    summary = t("registry.bad_name");
                    colour = Theme.BAD;
                    icon = Icon.BLOCK;
                }
            }
            var row = Ui.listRow(icon, colour, Component.literal(found.name()), summary, colour, actions);
            row.id("found-" + found.name());
            row.tooltip(found.address().isEmpty() ? summary
                    : NetScreen.joined(summary, t("registry.points", found.address())));
            body.child(row);
        }
    }

    private FlowLayout count(String key, int number) {
        var card = Ui.card();
        card.horizontalSizing(Sizing.expand(33));
        card.child(Txt.line(Component.literal(String.valueOf(number)), accent).centred()
                .horizontalSizing(Sizing.fill(100)));
        card.child(Txt.line(t(key), Theme.MUTED).centred().horizontalSizing(Sizing.fill(100)));
        return card;
    }

    private static Component left(long seconds) {
        return seconds < 0 ? t("registry.forever") : t("registry.left", duration(seconds));
    }

    // ---- names ----

    private void mine(FlowLayout body) {
        var mine = view.mine().stream().filter(d -> d.name().contains(filter)).toList();
        if (view.mine().isEmpty()) {
            body.child(Ui.emptyState(Icon.GLOBE, t("registry.mine.empty"), t("registry.mine.help"),
                    Ui.button("start-howto", t("registry.register"), Icon.PLUS, Btn.Style.PRIMARY, accent,
                            () -> show("howto"))));
        }
        for (var domain : mine) entry(body, domain);
        var others = view.others().stream().filter(d -> d.name().contains(filter)).toList();
        if (view.operator() && !view.others().isEmpty()) {
            body.child(Ui.heading(t("registry.others")));
            for (var domain : others) entry(body, domain);
        }
        if (!filter.isEmpty() && mine.isEmpty() && others.isEmpty()) {
            body.child(Ui.note(Icon.SEARCH, t("search.none", filter), Theme.MUTED));
        }
    }

    private FlowLayout row(ServiceView.Domain domain) {
        var summary = NetScreen.joined(left(domain.seconds()), domain.delegated() ? t("registry.delegated")
                : domain.address().isEmpty() ? t("registry.no_address")
                : t("registry.points", domain.address()));
        var actions = new ArrayList<io.wispforest.owo.ui.core.Component>();
        if (domain.mine()) {
            boolean open = managing.equals(domain.name());
            actions.add(Ui.button("manage-" + domain.name(), t(open ? "hide" : "registry.manage"), null,
                    Btn.Style.NORMAL, accent, () -> {
                        managing = open ? "" : domain.name();
                        refresh();
                    }));
        }
        if (view.operator()) {
            actions.add(Ui.iconButton("delete-" + domain.name(), Icon.TRASH, t("registry.delete.tip"),
                    () -> deleteDialog(domain.name())));
        }
        boolean ending = domain.seconds() >= 0 && domain.seconds() < RED_UNDER;
        var row = Ui.listRow(ending ? Icon.WARN : Icon.GLOBE, ending ? Theme.WARN : accent,
                Component.literal(domain.name()), summary, ending ? Theme.WARN : Theme.MUTED, actions);
        row.tooltip(NetScreen.joined(Component.literal(domain.name()), summary));
        return row;
    }

    /** A name's row and, while it is managed, what to type for it. Nothing here is saved, so it is no dialog. */
    private void entry(FlowLayout body, ServiceView.Domain domain) {
        body.child(row(domain));
        if (!domain.mine() || !managing.equals(domain.name())) return;
        var at = domain.address().isEmpty() ? "10.0.1.2" : domain.address();
        var card = textCard(null, t("registry.manage.text"));
        String[][] commands = { { "renew", "domain renew " + domain.name() },
                { "point", "domain set " + domain.name() + " @ A " + at },
                { "records", "domain records " + domain.name() },
                { "release", "domain release " + domain.name() } };
        for (var command : commands) {
            card.child(Txt.wrapped(t("registry.cmd." + command[0]), Theme.TEXT));
            card.child(command("copy-" + command[0], command[1]));
            if (command[0].equals("point")) card.child(Txt.wrapped(t("registry.cmd.point.explain"), Theme.MUTED));
        }
        body.child(card);
    }

    private void deleteDialog(String domain) {
        var dialog = new Dialog[1];
        dialog[0] = new Dialog(t("registry.delete.title", domain), t("delete"),
                d -> d.add(Txt.wrapped(t("registry.delete.text"), Theme.MUTED)),
                () -> send(dialog[0].revision, new ServiceAction.DeleteDomain(domain), dialog[0])).danger();
        dialog[0].revision = view.revision();
        open(dialog[0]);
    }

    @Override
    protected Runnable undo(String key) {
        return key.endsWith(".deleted") ? () -> send(new ServiceAction.RestoreDomain()) : null;
    }

    // ---- how to register ----

    private void howto(FlowLayout body) {
        var full = name.isEmpty() ? "myname" : name;
        if (full.indexOf('.') < 0 && !view.endings().isEmpty()) full = full + "." + view.endings().getFirst();
        String[] commands = { null, "domain check " + full, "domain register " + full,
                "domain set " + full + " @ A 10.0.1.2" };
        for (int step = 1; step <= commands.length; step++) {
            var card = textCard(t("registry.step." + step, step), t("registry.step." + step + ".text"));
            if (commands[step - 1] != null) card.child(command("copy-step" + step, commands[step - 1]));
            body.child(card);
        }
        var shortcut = textCard(t("registry.netsetup"), t("registry.netsetup.text"));
        shortcut.child(command("copy-netsetup", "netsetup"));
        body.child(shortcut);
    }

    // ---- providers ----

    private void providers(FlowLayout body) {
        body.child(Txt.wrapped(t("registry.providers.credits", view.credits()), Theme.MUTED));
        if (view.providers().isEmpty()) {
            body.child(Ui.emptyState(Icon.ROUTE, t("registry.providers.empty"), t("registry.providers.help"), null));
        }
        for (var provider : view.providers()) {
            var blocks = provider.blocks().isEmpty() ? t("registry.providers.none")
                    : Component.literal(provider.blocks());
            var summary = NetScreen.joined(Component.literal("AS" + provider.asn()),
                    provider.retired() ? t("registry.providers.retired") : blocks);
            var row = Ui.listRow(Icon.ROUTE, provider.mine() ? Theme.GOOD : accent,
                    Component.literal(provider.name()), summary, Theme.MUTED, List.of());
            row.tooltip(NetScreen.joined(Component.literal(provider.name()), summary));
            body.child(row);
        }
    }

    // ---- settings ----

    private void settings(FlowLayout body) {
        var card = Ui.card();
        var row = Ui.row();
        var words = Ui.stretch();
        words.child(Txt.line(t("password.title"), Theme.TEXT)
                .horizontalSizing(io.wispforest.owo.ui.core.Sizing.fill(100)));
        words.child(Txt.line(t(view.passwordSet() ? "password.on" : "password.off"),
                view.passwordSet() ? Theme.GOOD : Theme.MUTED)
                .horizontalSizing(io.wispforest.owo.ui.core.Sizing.fill(100)));
        row.child(words);
        row.child(Ui.button("password-edit", t(view.passwordSet() ? "change" : "set"), Icon.LOCK, Btn.Style.NORMAL,
                accent, this::passwordDialog));
        if (view.passwordSet()) {
            row.child(Ui.iconButton("password-remove", Icon.TRASH, t("password.remove"),
                    () -> confirm(t("password.remove"), t("password.remove.text"), t("remove"),
                            () -> send(new ServiceAction.SetPassword("")))));
        }
        if (view.passwordSet()) {
            row.child(Ui.button("lock-now", t("locked.lock_now"), Icon.LOCK, Btn.Style.GHOST, accent,
                    () -> send(new ServiceAction.LockNow())));
        }
        card.child(row);
        body.child(card);
        body.child(dev.trunkline.client.Controls.keepCard(view.pos(), accent));
        var facts = Ui.card();
        facts.child(Ui.fact(t("fact.hardware"), Component.literal(view.deviceId())));
        facts.child(Ui.fact(t("fact.position"), Component.literal(view.pos().toShortString())));
        body.child(facts);
    }
}
