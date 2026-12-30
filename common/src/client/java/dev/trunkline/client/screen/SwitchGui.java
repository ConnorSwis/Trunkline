package dev.trunkline.client.screen;

import static dev.trunkline.client.ui.Theme.t;

import dev.trunkline.client.ui.Btn;
import dev.trunkline.client.ui.DeviceReset;
import dev.trunkline.client.ui.Graph;
import dev.trunkline.client.ui.Icon;
import dev.trunkline.client.ui.Pager;
import dev.trunkline.client.ui.Theme;
import dev.trunkline.client.ui.Txt;
import dev.trunkline.client.ui.Ui;
import dev.trunkline.mod.gui.screen.Attached;
import dev.trunkline.mod.gui.screen.Health;
import dev.trunkline.mod.gui.screen.SwitchView;
import io.wispforest.owo.ui.container.FlowLayout;
import io.wispforest.owo.ui.core.Sizing;
import java.util.ArrayDeque;
import java.util.List;
import net.minecraft.network.chat.Component;

/** The switch screen: what is attached and how busy it is, and its name. */
public final class SwitchGui extends NetScreen<SwitchView> {
    private final ArrayDeque<Long> samples = new ArrayDeque<>();
    private long last = -1;
    private int ticks;
    private boolean showAdvanced;
    private int turned;
    private static final int DEVICES_A_PAGE = 4;

    public SwitchGui(SwitchView view) {
        super(view, Theme.SWITCH);
    }

    @Override
    public void tick() {
        super.tick();
        if (ticks++ % 10 != 0) return;
        if (last >= 0) {
            samples.add(Math.max(0, view.bytes() - last) * 2);
            if (samples.size() > Graph.SAMPLES) samples.removeFirst();
        }
        last = view.bytes();
    }

    @Override
    protected List<Nav> nav() {
        var overview = new Nav("overview", Icon.HOME, t("page.overview"));
        if (!view.manage()) return List.of(overview);
        return List.of(overview, new Nav("devices", Icon.MONITOR, t("page.devices")), new Nav("access", Icon.LOCK, t("page.access")),
                new Nav("settings", Icon.GEAR, t("page.settings")));
    }

    /** The name has its own control here. */
    @Override
    protected String namePage() {
        return null;
    }

    @Override
    protected Component heading() {
        return view.name().isEmpty() ? t("switch.title") : Component.literal(view.name());
    }

    @Override
    protected Icon deviceIcon() {
        return Icon.SWITCH;
    }

    @Override
    protected Component help(String page) {
        return t("tip.switch." + page);
    }

    @Override
    protected void buildToolbar(String page, FlowLayout toolbar) {
        toolbar.child(titleRow(t("page." + page),
                page.equals("settings") && view.manage() ? DeviceReset.button(this, view.pos()) : null));
    }

    @Override
    protected void buildBody(String page, FlowLayout body) {
        switch (page) {
            case "settings" -> settings(body);
            case "devices" -> devices(body);
            case "access" -> AccessPage.build(this, body, accent, view.approval(), view.waiting(), view.approved(),
                    view.passwordSet(), false);
            default -> overview(body);
        }
    }

    private void overview(FlowLayout body) {
        for (var problem : view.health().problems()) {
            if (problem.fix() == Health.Fix.SHOW_HELP) {
                body.child(Ui.problemCard(message(problem.text()), Ui.button("fix-show_help", t("show_me"), null,
                        Btn.Style.PRIMARY, accent, () -> openHelp(t("tip.connect")))));
            }
        }
        // North, south, west, east, top, bottom: the order of the router's drawing.
        var order = List.of(2, 3, 4, 5, 1, 0);
        if (view.manage() && !view.waiting().isEmpty()) {
            body.child(Ui.hint(Icon.LOCK, t("access.asking", view.waiting().size()), Ui.button("go-access",
                    t("show_me"), null, Btn.Style.PRIMARY, accent, () -> show("access"))));
        }
        // North, south, west, east, top, bottom: the order of the router's drawing.
        var sockets = view.links().stream().sorted(java.util.Comparator.comparingInt(l -> order.indexOf(l.side())))
                .map(link -> new Diagrams.Socket(t("diagram.side." + link.side()),
                attachedName(link.attached()), attachedIcon(link.attached()),
                link.attached() != Attached.NOTHING)).toList();
        body.child(new Diagrams.Faceplate(sockets, accent));
        // While something waits, its notice has the line.
        if (!view.tier().isEmpty() && (!view.manage() || view.waiting().isEmpty())) {
            body.child(Txt.line(t("tier.line", t("tier." + view.tier())), Theme.MUTED)
                    .horizontalSizing(Sizing.fill(100)));
        }
        if (!view.manage()) {
            body.child(Ui.note(Icon.LOCK, t("readonly.operator"), Theme.MUTED));
            return;
        }
        var traffic = Ui.card();
        traffic.child(Txt.line(t("traffic.title"), Theme.TEXT).horizontalSizing(Sizing.fill(100)));
        var graph = new Graph(() -> new long[][] { samples.stream().mapToLong(Long::longValue).toArray() }, accent);
        live(() -> graph.tooltip(t("traffic.switch_total", bytes(view.bytes()), view.packets(), view.drops())));
        traffic.child(graph);
        body.child(traffic);
    }

    private void devices(FlowLayout body) {
        var all = view.devices();
        if (all.isEmpty()) {
            body.child(Ui.emptyState(Icon.MONITOR, t("devices.empty"), t("devices.empty.help"), null));
            return;
        }
        int pages = (all.size() + DEVICES_A_PAGE - 1) / DEVICES_A_PAGE;
        turned = Math.clamp(turned, 0, pages - 1);
        for (var device : all.subList(turned * DEVICES_A_PAGE,
                Math.min(all.size(), (turned + 1) * DEVICES_A_PAGE))) {
            body.child(Ui.listRow(deviceIcon(device), device.online() ? accent : Theme.OFF, deviceName(device),
                    joined(device.address().isEmpty() ? t("device.no_address") : Component.literal(device.address()),
                            device.online() ? t("device.on") : t("device.off")),
                    Theme.MUTED, List.of()));
        }
        if (pages > 1) {
            body.child(Pager.row("devices", turned, pages, accent, to -> {
                turned = to;
                refresh();
            }));
        }
    }

    private void settings(FlowLayout body) {
        nameCard(body, "rename", view.name(), () -> nameDialog("device_name", view.name()));
        body.child(Ui.button("advanced", t("advanced"), showAdvanced ? Icon.UP : Icon.DOWN, Btn.Style.GHOST, accent,
                () -> {
                    showAdvanced = !showAdvanced;
                    refresh();
                }));
        if (!showAdvanced) return;
        var facts = Ui.card();
        facts.child(Ui.fact(t("fact.hardware"), Component.literal(view.deviceId())));
        facts.child(Ui.fact(t("fact.position"), Component.literal(view.pos().toShortString())));
        body.child(facts);
    }
}
