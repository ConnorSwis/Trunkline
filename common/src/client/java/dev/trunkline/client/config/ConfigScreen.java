package dev.trunkline.client.config;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonPrimitive;
import dev.trunkline.client.ui.Btn;
import dev.trunkline.client.ui.Icon;
import dev.trunkline.client.ui.KitScreen;
import dev.trunkline.client.ui.Pill;
import dev.trunkline.client.ui.Segmented;
import dev.trunkline.client.ui.TextInput;
import dev.trunkline.client.ui.Theme;
import dev.trunkline.client.ui.Toggle;
import dev.trunkline.client.ui.Txt;
import dev.trunkline.client.ui.Ui;
import dev.trunkline.client.ui.Widget;
import dev.trunkline.mod.ConfigEdit;
import dev.trunkline.mod.TrunklineMod;
import dev.trunkline.platform.Platform;
import io.wispforest.owo.ui.container.Containers;
import io.wispforest.owo.ui.container.FlowLayout;
import io.wispforest.owo.ui.core.Sizing;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/**
 * The settings of config/trunkline.json, a page for each of its groups; behind the Config button of the mods
 * list. It works on the title screen: nothing here needs a world, a player or the network.
 */
public final class ConfigScreen extends KitScreen {
    private static final Map<String, Icon> ICONS = Map.of("limits", Icon.GRAPH, "racks", Icon.COMPUTER,
            "registry", Icon.GLOBE, "web", Icon.PHONE, "storage", Icon.COPY, "network", Icon.ROUTE,
            "stats", Icon.MONITOR, "fax", Icon.PENCIL, "devices", Icon.GEAR, "tap", Icon.EYE);

    private final Screen parent;
    private final ConfigEdit edit;
    /** Text which was typed and cannot be used, by setting. */
    private final Map<ConfigEdit.Setting, String> refused = new HashMap<>();

    public ConfigScreen(Screen parent) {
        super(Theme.t("config.title"), Theme.ROUTER, ConfigEdit.settings().getFirst().section());
        this.parent = parent;
        this.edit = ConfigEdit.open(Platform.get().configDir().resolve("trunkline.json"));
    }

    @Override
    protected List<Nav> nav() {
        var out = new ArrayList<Nav>();
        ConfigEdit.settings().stream().map(ConfigEdit.Setting::section).distinct().forEach(section ->
                out.add(new Nav(section, ICONS.getOrDefault(section, Icon.GEAR), section(section))));
        return out;
    }

    private static Component section(String section) {
        return Theme.t("config.section." + section);
    }

    private static Component name(ConfigEdit.Setting setting) {
        return Theme.t("config.set." + setting.id());
    }

    private static Component description(ConfigEdit.Setting setting) {
        return Theme.t("config.set." + setting.id() + ".tip");
    }

    @Override
    protected Component heading() {
        return Theme.t("config.title");
    }

    @Override
    protected Component sentence() {
        return Theme.t("config.file");
    }

    @Override
    protected Pill pill() {
        if (!edit.readable()) return new Pill(Theme.t("config.pill.bad"), Icon.WARN, Theme.BAD);
        if (!refused.isEmpty()) return new Pill(Theme.t("config.pill.invalid"), Icon.WARN, Theme.BAD);
        if (edit.dirty()) return new Pill(Theme.t("config.pill.changed"), Icon.PENCIL, Theme.WARN);
        return new Pill(Theme.t("config.pill.clean"), Icon.CHECK, Theme.GOOD);
    }

    @Override
    protected Icon deviceIcon() {
        return Icon.GEAR;
    }

    @Override
    protected boolean scrolls() {
        return true;
    }

    @Override
    protected String namePage() {
        return null;
    }

    @Override
    protected Component help(String page) {
        return Theme.t("config.help");
    }

    @Override
    protected void buildToolbar(String page, FlowLayout toolbar) {
        toolbar.child(titleRow(section(page),
                Ui.button("config-done", Theme.t("config.done"), null, Btn.Style.PRIMARY, accent, this::done)));
        toolbar.child(Txt.wrapped(Theme.t("config.when"), Theme.MUTED));
        var client = net.minecraft.client.Minecraft.getInstance();
        if (client.getConnection() != null && !client.hasSingleplayerServer()) {
            toolbar.child(Txt.wrapped(Theme.t("config.remote"), Theme.WARN));
        }
        if (!edit.readable()) toolbar.child(Txt.wrapped(Theme.t("config.bad_file"), Theme.BAD));
    }

    @Override
    protected void buildBody(String page, FlowLayout body) {
        for (var setting : ConfigEdit.settings()) {
            if (setting.section().equals(page)) body.child(card(setting));
        }
    }

    private FlowLayout card(ConfigEdit.Setting setting) {
        var card = Ui.card();
        var id = setting.section() + "-" + setting.key();
        var row = Ui.row();
        var words = Ui.stretch();
        var name = Txt.line(name(setting), Theme.TEXT);
        name.horizontalSizing(Sizing.fill(100));
        words.child(name);
        row.child(words);
        var reset = Ui.iconButton("reset-" + id, Icon.RESET,
                Theme.t("config.reset", shown(setting.standard())), () -> {
                    refused.remove(setting);
                    edit.reset(setting);
                    refresh();
                });
        Runnable changed = () -> {
            reset.enabled(edit.readable() && (refused.containsKey(setting) || !edit.isStandard(setting)));
            refreshHeader();
        };
        var value = edit.value(setting);
        FlowLayout below = null;
        switch (setting.kind()) {
            case BOOLEAN -> {
                var toggle = new Toggle(value.getAsBoolean(), accent, on -> {
                    edit.set(setting, new JsonPrimitive(on));
                    changed.run();
                });
                toggle.id("set-" + id);
                toggle.enabled(edit.readable());
                row.child(toggle);
            }
            case NUMBER, TEXT -> row.child(field(setting, id, card, changed));
            case CHOICE -> below = choice(setting, id, changed);
            case LIST -> below = list(setting, id);
        }
        reset.enabled(edit.readable() && (refused.containsKey(setting) || !edit.isStandard(setting)));
        row.child(reset);
        card.child(0, row);
        card.child(1, Txt.wrapped(description(setting), Theme.MUTED));
        if (below != null) card.child(below);
        return card;
    }

    private static String shown(JsonElement value) {
        if (value.isJsonArray()) {
            var out = new ArrayList<String>();
            value.getAsJsonArray().forEach(e -> out.add(e.getAsString()));
            return out.isEmpty() ? "-" : String.join(", ", out);
        }
        if (value.getAsJsonPrimitive().isBoolean()) {
            return Theme.t(value.getAsBoolean() ? "on" : "off").getString();
        }
        return value.getAsString().isEmpty() ? "-" : value.getAsString();
    }

    private Component reason(ConfigEdit.Setting setting) {
        if (setting.kind() == ConfigEdit.Kind.NUMBER) {
            return Theme.t("config.invalid.number", ConfigEdit.least(setting));
        }
        var special = "config.invalid." + setting.id();
        return net.minecraft.client.resources.language.I18n.exists("gui.trunkline." + special) ? Theme.t(special)
                : Theme.t("config.invalid.text");
    }

    private FlowLayout field(ConfigEdit.Setting setting, String id, FlowLayout card, Runnable changed) {
        var number = setting.kind() == ConfigEdit.Kind.NUMBER;
        var error = Txt.wrapped(reason(setting), Theme.BAD);
        var input = new TextInput[1];
        input[0] = new TextInput("set-" + id, refused.getOrDefault(setting, edit.value(setting).getAsString()),
                number ? 11 : 100, null, typed -> {
                    boolean ok = number ? edit.setNumber(setting, typed)
                            : edit.set(setting, new JsonPrimitive(typed.trim()));
                    if (ok) refused.remove(setting);
                    else refused.put(setting, typed);
                    input[0].invalid(!ok);
                    boolean shown = card.children().contains(error);
                    if (ok && shown) card.removeChild(error);
                    else if (!ok && !shown) card.child(error);
                    changed.run();
                });
        input[0].box().active = edit.readable();
        input[0].box().setEditable(edit.readable());
        if (refused.containsKey(setting)) {
            input[0].invalid(true);
            card.child(error);
        }
        var out = Containers.verticalFlow(Sizing.fixed(number ? 64 : 120), Sizing.content());
        out.child(input[0].component());
        return out;
    }

    private FlowLayout choice(ConfigEdit.Setting setting, String id, Runnable changed) {
        var present = edit.value(setting).getAsString();
        var out = Ui.column();
        var labels = ConfigEdit.BACKBONE.stream().map(o -> Theme.t("config.backbone." + o)).toList();
        var control = new Segmented(labels, ConfigEdit.BACKBONE.indexOf(present.equals("physical") ? "limited" : present),
                accent, next -> {
                    edit.set(setting, new JsonPrimitive(ConfigEdit.BACKBONE.get(next)));
                    changed.run();
                });
        control.id("set-" + id);
        control.enabled(edit.readable());
        out.child(control);
        return out;
    }

    /** One line for each entry with a button to take it off, and a field with a button to add one. */
    private FlowLayout list(ConfigEdit.Setting setting, String id) {
        var out = Ui.column();
        out.gap(2);
        var entries = edit.value(setting).getAsJsonArray();
        if (entries.isEmpty()) out.child(Txt.line(Theme.t("config.list.empty"), Theme.OFF));
        for (int i = 0; i < entries.size(); i++) {
            var row = Ui.row();
            var words = Ui.stretch();
            var text = Txt.line(Component.literal(entries.get(i).getAsString()), Theme.TEXT);
            text.horizontalSizing(Sizing.fill(100));
            words.child(text);
            row.child(words);
            int at = i;
            var remove = Ui.iconButton("remove-" + id + "-" + i, Icon.TRASH, Theme.t("config.list.remove"), () -> {
                var next = entries.deepCopy();
                next.remove(at);
                edit.set(setting, next);
                refresh();
            });
            remove.enabled(edit.readable());
            row.child(remove);
            out.child(row);
        }
        var typed = new String[] { "" };
        var error = Txt.wrapped(reason(setting), Theme.BAD);
        var input = new TextInput("add-" + id, "", 100, null, next -> {
            typed[0] = next.trim();
            if (out.children().contains(error)) out.removeChild(error);
        });
        input.box().setEditable(edit.readable());
        var row = Ui.row();
        var words = Ui.stretch();
        words.child(input.component());
        row.child(words);
        Widget add = Ui.button("add-" + id + "-button", Theme.t("config.list.add"), Icon.PLUS, Btn.Style.NORMAL,
                accent, () -> {
                    if (typed[0].isEmpty()) return;
                    JsonArray next = entries.deepCopy();
                    next.add(typed[0]);
                    if (edit.set(setting, next)) {
                        refresh();
                    } else {
                        input.invalid(true);
                        if (!out.children().contains(error)) out.child(error);
                    }
                });
        add.enabled(edit.readable());
        row.child(add);
        out.child(row);
        return out;
    }

    private void done() {
        if (!refused.isEmpty()) {
            show(refused.keySet().iterator().next().section());
            toast(Theme.t("config.fix_first"), false, null);
            return;
        }
        // Nothing could be changed in a file which cannot be read.
        if (!edit.readable()) {
            leave();
            return;
        }
        try {
            edit.save();
        } catch (IOException e) {
            TrunklineMod.LOG.error("Could not save config/trunkline.json", e);
            toast(Theme.t("config.save_failed"), false, null);
            return;
        }
        leave();
    }

    private void leave() {
        minecraft.setScreen(parent);
    }

    /** Escape and the cross: what was not saved is asked about first. */
    @Override
    public void onClose() {
        if (!edit.dirty() && refused.isEmpty()) {
            leave();
            return;
        }
        confirm(Theme.t("discard.title"), Theme.t("discard.text"), Theme.t("discard.yes"), this::leave);
    }

    /** Outside a world there is nothing behind the window but the menu's own background. */
    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float delta) {
        if (minecraft.level == null) renderPanorama(g, delta);
        super.render(g, mouseX, mouseY, delta);
    }

    @Override
    public boolean isPauseScreen() {
        return true;
    }
}
