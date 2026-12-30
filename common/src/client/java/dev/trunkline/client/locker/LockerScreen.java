package dev.trunkline.client.locker;

import dev.trunkline.client.ui.Btn;
import dev.trunkline.client.ui.Icon;
import dev.trunkline.client.ui.KitScreen;
import dev.trunkline.client.ui.Pill;
import dev.trunkline.client.ui.TextInput;
import dev.trunkline.client.ui.Theme;
import dev.trunkline.client.ui.Toggle;
import dev.trunkline.client.ui.Txt;
import dev.trunkline.client.ui.Ui;
import dev.trunkline.mod.locker.LockerAction;
import dev.trunkline.mod.locker.LockerPackets;
import dev.trunkline.mod.locker.LockerView;
import dev.trunkline.platform.ClientPlatform;
import io.wispforest.owo.ui.container.FlowLayout;
import io.wispforest.owo.ui.core.HorizontalAlignment;
import io.wispforest.owo.ui.core.Sizing;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.FormattedCharSequence;

/** The owner's screen: six slots, one slot, a fresh code, and the network. Nothing scrolls at 427 by 240. */
public final class LockerScreen extends KitScreen {
    private static final int ACCENT = Theme.LOCKER;
    private static final int NETWORKS_A_PAGE = 2;

    private final BlockPos pos;
    private LockerView view;
    /** The slot of the "slot" and "fresh" pages, from 1. */
    private int slot = 1;
    private final Map<String, String> form = new HashMap<>();
    private int turned;
    /** The keypad is on top: this screen is coming back, so it does not say goodbye. */
    boolean keypadOnTop;

    LockerScreen(BlockPos pos, LockerView view) {
        super(Component.translatable("block.trunkline.pickup_locker"), ACCENT, view.fresh() > 0 ? "fresh" : "slots");
        this.pos = pos;
        this.view = view;
        if (view.fresh() > 0) slot = view.fresh();
    }

    BlockPos pos() {
        return pos;
    }

    @Override
    protected BlockPos factsAt() {
        return pos;
    }

    public LockerView view() {
        return view;
    }

    void update(LockerView next) {
        view = next;
        if (next.fresh() > 0) {
            slot = next.fresh();
            show("fresh");
        } else {
            refresh();
        }
        if (!next.message().isEmpty() && uiAdapter != null) toast(say("msg." + next.message()), false, null);
    }

    private static Component say(String key, Object... args) {
        return Theme.t("locker." + key, args);
    }

    private void send(LockerAction action) {
        ClientPlatform.get().send(new LockerPackets.Act(pos, action));
    }

    @Override
    public void removed() {
        super.removed();
        // Not when only the keypad goes on top. The game removes this screen before it shows the next one.
        if (!keypadOnTop && ClientPlatform.get().canSend(LockerPackets.Act.TYPE)) {
            send(new LockerAction.Close());
        }
    }

    @Override
    public void added() {
        super.added();
        keypadOnTop = false;
    }

    private void keypad() {
        keypadOnTop = true;
        minecraft.setScreen(new KeypadScreen(pos, "", this));
    }

    @Override
    public void show(String next) {
        turned = 0;
        // The key is hidden again as soon as its page closes.
        if (page().equals("network") && !next.equals("network") && !view.key().isEmpty()) {
            send(new LockerAction.HideKey());
        }
        if (next.equals("network")) send(new LockerAction.Network());
        super.show(next);
    }

    @Override
    protected List<Nav> nav() {
        return List.of(new Nav("slots", Icon.LOCK, say("page.slots")),
                new Nav("network", Icon.WIFI, say("page.network")),
                new Nav("password", Icon.EYE, say("page.password")));
    }

    @Override
    protected String namePage() {
        return "password";
    }

    @Override
    protected Component heading() {
        return Component.translatable("block.trunkline.pickup_locker");
    }

    @Override
    protected Component sentence() {
        return say("sentence");
    }

    @Override
    protected Pill pill() {
        boolean online = !view.address().isEmpty();
        return new Pill(say(online ? "pill.online" : "pill.local"), online ? Icon.CHECK : Icon.LOCK,
                online ? Theme.GOOD : Theme.MUTED);
    }

    @Override
    protected Icon deviceIcon() {
        return Icon.LOCK;
    }

    @Override
    protected void buildToolbar(String page, FlowLayout toolbar) {
        var title = page.equals("network") ? say("page.network")
                : page.equals("password") ? say("page.password")
                : page.equals("slots") ? say("page.slots") : say("slot", slot);
        Btn keypad = page.equals("slots") ? button("keypad", say("keypad"), Btn.Style.NORMAL, this::keypad) : null;
        toolbar.child(titleRow(title, keypad));
    }

    @Override
    protected Component help(String page) {
        return say("help." + (page.equals("network") || page.equals("password") ? page : "slots"));
    }

    @Override
    protected void buildBody(String page, FlowLayout body) {
        switch (page) {
            case "slot" -> one(body);
            case "fresh" -> fresh(body);
            case "network" -> network(body);
            case "password" -> password(body);
            default -> slots(body);
        }
    }

    private Btn button(String id, Component label, Btn.Style style, Runnable action) {
        return Ui.button(id, label, null, style, ACCENT, action);
    }

    private static Component contents(LockerView.Slot box) {
        if (box.things().isEmpty()) return say("empty");
        MutableComponent out = Component.empty();
        for (var thing : box.things()) {
            if (!out.getSiblings().isEmpty()) out.append(", ");
            var item = BuiltInRegistries.ITEM.get(ResourceLocation.parse(thing.item()));
            out.append(Component.literal(thing.count() + " ")).append(item.getDescription());
        }
        return out;
    }

    private void slots(FlowLayout body) {
        for (int row = 0; row < view.slots().size(); row += 2) {
            var line = Ui.row();
            for (int i = row; i < Math.min(row + 2, view.slots().size()); i++) {
                var box = view.slots().get(i);
                int number = i + 1;
                var label = box.used() ? say(box.keep() ? "slot.kept" : "slot.used", number, box.code())
                        : say("slot.free", number);
                var button = button("slot-" + number, label, box.used() ? Btn.Style.PRIMARY : Btn.Style.NORMAL,
                        () -> {
                            if (view.slots().get(number - 1).used()) {
                                slot = number;
                                form.remove("code");
                                show("slot");
                            } else {
                                send(new LockerAction.Open(number));
                            }
                        });
                button.horizontalSizing(Sizing.fill(49));
                if (box.used()) button.tooltip(contents(box));
                line.child(button);
            }
            body.child(line);
        }
    }

    private void one(FlowLayout body) {
        var box = view.slots().get(slot - 1);
        if (!box.used()) {
            body.child(Txt.wrapped(say("now_free"), Theme.MUTED));
            body.child(button("back", say("back"), Btn.Style.PRIMARY, () -> show("slots")));
            return;
        }
        body.child(new BigDigits(box.code(), contentWidth() - 8, 3));
        body.child(Txt.wrapped(contents(box), Theme.MUTED).atMost(2).centred());
        var first = Ui.row();
        first.child(button("open", say("open"), Btn.Style.PRIMARY, () -> send(new LockerAction.Open(slot))));
        first.child(button("new-code", say("new_code"), Btn.Style.NORMAL,
                () -> send(new LockerAction.NewCode(slot))));
        var free = button("free", say("make_free"), Btn.Style.NORMAL, () -> send(new LockerAction.Free(slot)));
        free.enabled(box.things().isEmpty());
        first.child(free);
        body.child(first);
        var second = Ui.row();
        var words = Ui.stretch();
        var input = new TextInput("code", form.getOrDefault("code", ""), 4, say("code_hint"),
                value -> form.put("code", value));
        words.child(input.component());
        second.child(words);
        second.child(button("set-code", say("set_code"), Btn.Style.NORMAL, () -> {
            send(new LockerAction.SetCode(slot, form.getOrDefault("code", "")));
            form.remove("code");
            input.box().setValue("");
        }));
        body.child(second);
        var third = Ui.row();
        var label = Ui.stretch();
        label.child(Txt.line(say("keep"), Theme.TEXT).horizontalSizing(Sizing.fill(100)));
        third.child(label);
        third.child(new Toggle(box.keep(), ACCENT, on -> send(new LockerAction.Keep(slot, on))));
        body.child(third);
    }

    private void fresh(FlowLayout body) {
        var box = view.slots().get(slot - 1);
        body.child(Txt.wrapped(say("fresh"), Theme.MUTED).centred());
        body.child(new BigDigits(box.code(), contentWidth() - 8, 5));
        var row = Ui.row();
        row.horizontalAlignment(HorizontalAlignment.CENTER);
        row.child(button("done", say("done"), Btn.Style.PRIMARY, () -> show("slots")));
        row.child(button("change", say("change"), Btn.Style.NORMAL, () -> show("slot")));
        body.child(row);
    }

    private void password(FlowLayout body) {
        body.child(Txt.wrapped(say(view.passwordSet() ? "password.set" : "password.none"), Theme.MUTED));
        var input = new TextInput("password", form.getOrDefault("password", ""), 64, say("password.hint"),
                value -> form.put("password", value));
        input.box().setFormatter((text, at) -> FormattedCharSequence.forward("\u2022".repeat(text.length()),
                Style.EMPTY));
        body.child(input.component());
        var row = Ui.row();
        row.child(button("set-password", say("password.save"), Btn.Style.PRIMARY, () -> {
            var typed = form.getOrDefault("password", "");
            if (typed.isEmpty()) return;
            send(new LockerAction.SetPassword(typed));
            form.remove("password");
            input.box().setValue("");
        }));
        if (view.passwordSet()) {
            row.child(button("remove-password", say("password.remove"), Btn.Style.NORMAL,
                    () -> confirm(say("password.remove"), say("password.remove.text"), say("password.remove"),
                            () -> send(new LockerAction.SetPassword("")))));
            row.child(button("lock-now", Theme.t("locked.lock_now"), Btn.Style.NORMAL,
                    () -> send(new LockerAction.LockNow())));
        }
        body.child(row);
    }

    private void network(FlowLayout body) {
        body.child(Ui.fact(say("address"), view.address().isEmpty() ? say("no_address")
                : Component.literal(view.address())));
        if (view.key().isEmpty()) {
            body.child(button("show-key", say("show_key"), Btn.Style.NORMAL,
                    () -> send(new LockerAction.ShowKey())));
        } else {
            body.child(Ui.fact(say("key"), Component.literal(view.key())));
            var keys = Ui.row();
            keys.child(button("copy-key", say("copy_key"), Btn.Style.NORMAL,
                    () -> minecraft.keyboardHandler.setClipboard(view.key())));
            keys.child(button("new-key", say("new_key"), Btn.Style.NORMAL,
                    () -> confirm(say("new_key"), say("new_key.text"), say("new_key"),
                            () -> send(new LockerAction.NewKey()))));
            body.child(keys);
        }
        var attached = Ui.row();
        var words = Ui.stretch();
        words.child(Txt.line(say("attached"), Theme.TEXT).horizontalSizing(Sizing.fill(100)));
        attached.child(words);
        attached.child(new Toggle(view.attached(), ACCENT, on -> send(new LockerAction.Attached(on))));
        body.child(attached);
        if (!view.ssid().isEmpty()) {
            var joined = Ui.row();
            var name = Ui.stretch();
            name.child(Txt.line(say("wifi", view.ssid()), Theme.TEXT).horizontalSizing(Sizing.fill(100)));
            joined.child(name);
            joined.child(button("leave", say("leave"), Btn.Style.NORMAL, () -> send(new LockerAction.Leave())));
            body.child(joined);
            return;
        }
        if (view.networks().isEmpty()) return;
        body.child(new TextInput("wifi-key", form.getOrDefault("wifi-key", ""), 64, say("wifi_key_hint"),
                value -> form.put("wifi-key", value)).component());
        var rows = new ArrayList<Btn>();
        for (int i = 0; i < view.networks().size(); i++) {
            var net = view.networks().get(i);
            var join = button("join-" + i, say(net.locked() ? "join.locked" : "join", net.ssid()), Btn.Style.NORMAL,
                    () -> send(new LockerAction.Join(net.ssid(), net.kind(), net.owner(),
                            form.getOrDefault("wifi-key", ""))));
            join.horizontalSizing(Sizing.fill(100));
            rows.add(join);
        }
        int pages = (rows.size() + NETWORKS_A_PAGE - 1) / NETWORKS_A_PAGE;
        turned = Math.clamp(turned, 0, pages - 1);
        rows.subList(turned * NETWORKS_A_PAGE, Math.min(rows.size(), (turned + 1) * NETWORKS_A_PAGE))
                .forEach(body::child);
        if (pages > 1) {
            body.child(button("more", say("more"), Btn.Style.NORMAL, () -> {
                turned = (turned + 1) % pages;
                refresh();
            }));
        }
    }
}
