package dev.trunkline.client.screen;

import static dev.trunkline.client.ui.Theme.t;

import dev.trunkline.client.ui.Btn;
import dev.trunkline.client.ui.DeviceReset;
import dev.trunkline.client.ui.Icon;
import dev.trunkline.client.ui.Theme;
import dev.trunkline.client.ui.Toggle;
import dev.trunkline.client.ui.Txt;
import dev.trunkline.client.ui.Ui;
import dev.trunkline.client.ui.Widget;
import dev.trunkline.mod.gui.screen.RelayView;
import dev.trunkline.mod.gui.screen.ScreenAction;
import io.wispforest.owo.ui.container.Containers;
import io.wispforest.owo.ui.container.FlowLayout;
import io.wispforest.owo.ui.core.OwoUIDrawContext;
import io.wispforest.owo.ui.core.Sizing;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;

/** The Network Relay screen: its six sides as a cube unfolded, and how it is reached over the network. */
public final class RelayGui extends NetScreen<RelayView> {
    /** The side the slider drives; north to begin with. */
    private int chosen = 2;

    public RelayGui(RelayView view) {
        super(view, Theme.RELAY);
    }

    @Override
    protected List<Nav> nav() {
        var sides = new Nav("overview", Icon.HOME, t("page.overview"));
        if (!view.manage()) return List.of(sides);
        return List.of(sides, new Nav("remote", Icon.GLOBE, t("page.remote")),
                new Nav("settings", Icon.GEAR, t("page.settings")));
    }

    /** The name has its own control here. */
    @Override
    protected String namePage() {
        return null;
    }

    @Override
    protected Component heading() {
        return view.name().isEmpty() ? t("relay.title") : Component.literal(view.name());
    }

    @Override
    protected Icon deviceIcon() {
        return Icon.PLUG;
    }

    @Override
    protected Component help(String page) {
        return t("tip.relay." + page);
    }

    @Override
    protected void buildToolbar(String page, FlowLayout toolbar) {
        toolbar.child(titleRow(t("page." + page),
                page.equals("settings") && view.manage() ? DeviceReset.button(this, view.pos()) : null));
    }

    @Override
    protected void buildBody(String page, FlowLayout body) {
        switch (page) {
            case "remote" -> remote(body);
            case "settings" -> settings(body);
            default -> sides(body);
        }
    }

    private RelayView.Side side(int index) {
        return view.sides().stream().filter(s -> s.side() == index).findFirst()
                .orElse(new RelayView.Side(index, 0, 0));
    }

    /** One face of the unfolded cube: what comes in and what goes out. */
    private final class Face extends Widget {
        private final int index;

        Face(int index) {
            this.index = index;
            sizing(Sizing.fill(100), Sizing.fixed(34));
            id("face-" + index);
            if (!view.manage()) enabled(false);
        }

        @Override
        protected void press(double x, double y) {
            chosen = index;
            refresh();
        }

        @Override
        public void draw(OwoUIDrawContext context, int mouseX, int mouseY, float partialTicks, float delta) {
            var now = side(index);
            boolean selected = view.manage() && index == chosen;
            int edge = selected ? accent : now.input() + now.output() > 0 ? Theme.shade(accent, 0.6f) : Theme.BORDER;
            Theme.framed(context, x, y, width, height, isHovered() ? Theme.CARD_HOVER : Theme.CARD, edge);
            var font = Minecraft.getInstance().font;
            Diagrams.centred(context, t("diagram.side." + index), x + width / 2, y + 3, width - 4, Theme.TEXT);
            bar(context, y + 14, t("relay.in"), now.input(), Theme.LIGHT_IDLE);
            bar(context, y + 23, t("relay.out"), now.output(), accent);
        }

        /** A redstone strength as a bar of fifteen steps and its number. */
        private void bar(OwoUIDrawContext context, int top, Component name, int power, int colour) {
            var font = Minecraft.getInstance().font;
            context.drawString(font, name, x + 4, top, Theme.MUTED, false);
            int from = x + 24, to = x + width - 16;
            context.fill(from, top + 1, to, top + 6, Theme.FIELD);
            context.fill(from, top + 1, from + (to - from) * power / 15, top + 6, colour);
            var number = String.valueOf(power);
            context.drawString(font, number, x + width - 3 - font.width(number), top,
                    power > 0 ? Theme.TEXT : Theme.MUTED, false);
        }
    }

    /** The sixteen redstone strengths in a row: a click drives the chosen side with one. */
    private final class Power extends Widget {
        private int value;
        private final java.util.function.IntConsumer changed;

        Power(int value, java.util.function.IntConsumer changed) {
            this.value = value;
            this.changed = changed;
            sizing(Sizing.fill(100), Sizing.fixed(16));
        }

        private void choose(int next) {
            if (next < 0 || next > 15 || next == value) return;
            value = next;
            changed.accept(next);
        }

        @Override
        protected void press(double x, double y) {
            choose(Math.clamp((int) (x * 16 / Math.max(1, width)), 0, 15));
        }

        @Override
        public boolean onKeyPress(int key, int scan, int modifiers) {
            if (key == org.lwjgl.glfw.GLFW.GLFW_KEY_LEFT || key == org.lwjgl.glfw.GLFW.GLFW_KEY_RIGHT) {
                choose(value + (key == org.lwjgl.glfw.GLFW.GLFW_KEY_LEFT ? -1 : 1));
                return true;
            }
            return false;
        }

        @Override
        public void draw(OwoUIDrawContext context, int mouseX, int mouseY, float partialTicks, float delta) {
            var font = Minecraft.getInstance().font;
            for (int i = 0; i < 16; i++) {
                int left = x + i * width / 16, right = x + (i + 1) * width / 16 - 1;
                boolean over = isHovered() && mouseX >= left && mouseX <= right;
                int fill = i == 0 ? 0xFF2F394B : Theme.mix(0xFF3A1416, 0xFFFF3B30, i / 15f);
                context.fill(left, y, right, y + height, i <= value && value > 0 ? fill : over ? 0xFF3A465C
                        : Theme.FIELD);
                if (i == value) context.renderOutline(left, y, right - left, height, Theme.TEXT);
                var number = String.valueOf(i);
                context.drawString(font, number, left + (right - left - font.width(number)) / 2 + 1, y + 4,
                        Theme.TEXT, false);
            }
        }
    }

    private void sides(FlowLayout body) {
        var net = Ui.column();
        net.gap(2);
        // Top over north, bottom under it, and the four walls in a row between.
        net.child(netRow(-1, 1, -1, -1));
        net.child(netRow(4, 2, 5, 3));
        net.child(netRow(-1, 0, -1, -1));
        body.child(net);
        if (!view.manage()) {
            body.child(Ui.note(Icon.LOCK, t("readonly.operator"), Theme.MUTED));
            return;
        }
        var card = Ui.card();
        var now = side(chosen);
        var label = Txt.line(t("relay.output", t("diagram.side." + chosen), now.output()), Theme.TEXT);
        label.horizontalSizing(Sizing.fill(100));
        card.child(label);
        var picker = new Power(now.output(), power -> send(new ScreenAction.RelayOutput(chosen, power)));
        picker.id("relay-output");
        card.child(picker);
        body.child(card);
    }

    private FlowLayout netRow(int... faces) {
        var row = Ui.row();
        row.gap(2);
        for (int face : faces) {
            var cell = Containers.verticalFlow(Sizing.expand(24), Sizing.fixed(34));
            if (face >= 0) cell.child(new Face(face));
            row.child(cell);
        }
        return row;
    }

    private void remote(FlowLayout body) {
        var card = Ui.card();
        card.child(Ui.fact(t("relay.address"), view.address().isEmpty() ? t("device.no_address")
                : Component.literal(view.address())));
        card.child(Ui.fact(t("relay.port"), Component.literal(String.valueOf(view.portNumber()))));
        card.child(Ui.fact(t("relay.key"), !view.keySet() ? t("relay.key.none")
                : view.key().isEmpty() ? t("relay.key.hidden") : Component.literal(view.key())));
        var buttons = Ui.row();
        if (view.keySet() && view.key().isEmpty()) {
            buttons.child(Ui.button("relay-show", t("show"), Icon.EYE, Btn.Style.NORMAL, accent,
                    () -> send(new ScreenAction.RelayShowKey())));
        } else if (view.keySet()) {
            buttons.child(Ui.button("relay-hide", t("hide"), Icon.EYE, Btn.Style.NORMAL, accent,
                    () -> send(new ScreenAction.RelayHideKey())));
            buttons.child(Ui.button("relay-copy", t("copy"), Icon.COPY, Btn.Style.NORMAL, accent, () -> {
                Minecraft.getInstance().keyboardHandler.setClipboard(view.key());
                toast(t("copied"), true, null);
            }));
        }
        buttons.child(Ui.button("relay-new", t(view.keySet() ? "relay.key.replace" : "relay.key.make"), Icon.RESET,
                Btn.Style.NORMAL, accent, () -> {
                    if (!view.keySet()) send(new ScreenAction.RelayNewKey());
                    else confirm(t("relay.key.replace"), t("relay.key.replace.text"), t("relay.key.replace"),
                            () -> send(new ScreenAction.RelayNewKey()));
                }));
        card.child(buttons);
        body.child(card);
        var attached = Ui.card();
        var row = Ui.row();
        var words = Ui.stretch();
        words.child(Txt.line(t("relay.attached"), Theme.TEXT).horizontalSizing(Sizing.fill(100)));
        words.child(Txt.wrapped(t("relay.attached.help"), Theme.MUTED).atMost(2));
        row.child(words);
        var toggle = new Toggle(view.attached(), accent, on -> send(new ScreenAction.RelayAttached(on)));
        toggle.id("relay-attached");
        row.child(toggle);
        attached.child(row);
        body.child(attached);
    }

    private void settings(FlowLayout body) {
        nameCard(body, "rename", view.name(), () -> nameDialog("device_name", view.name()));
        passwordSection(body, view.passwordSet());
        var facts = Ui.card();
        facts.child(Ui.fact(t("fact.hardware"), Component.literal(view.deviceId())));
        facts.child(Ui.fact(t("fact.position"), Component.literal(view.pos().toShortString())));
        body.child(facts);
    }
}
