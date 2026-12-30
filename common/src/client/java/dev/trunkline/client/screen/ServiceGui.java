package dev.trunkline.client.screen;

import static dev.trunkline.client.ui.Theme.t;

import dev.trunkline.client.ui.Btn;
import dev.trunkline.client.ui.Dialog;
import dev.trunkline.client.ui.Icon;
import dev.trunkline.client.ui.KitScreen;
import dev.trunkline.client.ui.Pill;
import dev.trunkline.client.ui.Theme;
import dev.trunkline.client.ui.Txt;
import dev.trunkline.client.ui.Ui;
import dev.trunkline.mod.gui.services.ServiceAction;
import dev.trunkline.mod.gui.services.ServicePackets;
import dev.trunkline.mod.gui.services.ServiceView;
import dev.trunkline.platform.ClientPlatform;
import io.wispforest.owo.ui.container.FlowLayout;
import java.util.ArrayDeque;
import java.util.Locale;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;

/** A screen showing one of the {@link ServiceView}s and sending {@link ServiceAction}s back. */
public abstract class ServiceGui<V extends ServiceView> extends KitScreen {
    protected V view;
    /** The dialog each action came from, or null; answers come in the order of the actions. */
    private final ArrayDeque<java.util.Optional<Dialog>> pending = new ArrayDeque<>();

    protected ServiceGui(V view, int accent, String firstPage) {
        super(Component.empty(), accent, firstPage);
        this.view = view;
    }

    public V view() {
        return view;
    }

    public BlockPos pos() {
        return view.pos();
    }

    boolean shows(ServiceView next) {
        return next.getClass() == view.getClass() && next.pos().equals(view.pos());
    }

    @SuppressWarnings("unchecked")
    void update(ServiceView next) {
        view = (V) next;
        refresh();
    }

    void answer(ServicePackets.Answer answer) {
        if (answer.close()) {
            Minecraft.getInstance().setScreen(null);
            if (Minecraft.getInstance().player != null) {
                Minecraft.getInstance().player.displayClientMessage(Component.translatable(answer.key()), true);
            }
            return;
        }
        var dialog = pending.isEmpty() ? null : pending.poll().orElse(null);
        if (answer.key().isEmpty()) return;
        var text = Component.translatable(answer.key());
        if (dialog != null && dialog == dialog()) {
            if (answer.ok()) closeDialog();
            else {
                dialog.revision = view.revision();
                dialog.error(text);
                return;
            }
        }
        toast(text, answer.ok(), answer.ok() ? undo(answer.key()) : null);
    }

    /** What the toast for a successful action offers to take back, or null. */
    protected Runnable undo(String key) {
        return null;
    }

    protected void send(ServiceAction action) {
        send(view.revision(), action, null);
    }

    protected void send(int revision, ServiceAction action, Dialog from) {
        pending.add(java.util.Optional.ofNullable(from));
        ClientPlatform.get().send(new ServicePackets.Act(view.pos(), revision, action));
    }

    @Override
    public void removed() {
        super.removed();
        if (ClientPlatform.get().canSend(ServicePackets.Act.TYPE)) {
            ClientPlatform.get().send(new ServicePackets.Act(view.pos(), view.revision(), new ServiceAction.Close()));
        }
    }

    // ---- shared pieces ----

    @Override
    protected net.minecraft.core.BlockPos device() {
        return view.pos();
    }

    @Override
    protected Component sentence() {
        return NetScreen.message(view.health().sentence());
    }

    @Override
    protected Pill pill() {
        return switch (view.health().level()) {
            case ONLINE -> new Pill(t("pill.online"), Icon.CHECK, Theme.GOOD);
            case ATTENTION -> new Pill(t("pill.attention"), Icon.WARN, Theme.WARN);
            case OFF -> new Pill(t("pill.off"), Icon.OFF, Theme.OFF);
        };
    }

    protected static Component words(dev.trunkline.mod.gui.screen.Health.Msg msg) {
        return NetScreen.message(msg);
    }

    /** How long, in the largest unit which fits. */
    static Component duration(long seconds) {
        if (seconds >= 2 * 86400) return t("time.days", seconds / 86400);
        if (seconds >= 2 * 3600) return t("time.hours", seconds / 3600);
        if (seconds >= 120) return t("time.minutes", seconds / 60);
        return t("time.seconds", seconds);
    }

    static String lower(Enum<?> value) {
        return value.name().toLowerCase(Locale.ROOT);
    }

    /** A card with a heading and wrapped text. */
    static FlowLayout textCard(Component heading, Component text) {
        var card = Ui.card();
        if (heading != null) card.child(Txt.wrapped(heading, Theme.TEXT));
        card.child(Txt.wrapped(text, Theme.MUTED));
        return card;
    }

    /** A command to type at a computer, with a button which copies it. */
    FlowLayout command(String id, String command) {
        var row = Ui.row();
        row.padding(io.wispforest.owo.ui.core.Insets.of(2, 2, 6, 2));
        row.surface(Theme.framed(Theme.FIELD, Theme.BORDER));
        var words = Ui.stretch();
        words.child(Txt.wrapped(Component.literal(command), Theme.TEXT));
        row.child(words);
        row.child(Ui.iconButton(id, Icon.COPY, t("copy"), () -> {
            Minecraft.getInstance().keyboardHandler.setClipboard(command);
            toast(t("copied"), true, null);
        }));
        return row;
    }

    /** Set, change or remove the password programs need to configure the device. */
    void passwordDialog() {
        var value = new String[] { "" };
        var shown = new boolean[1];
        var dialog = new Dialog[1];
        dialog[0] = new Dialog(t("password.title"), t("save"), d -> {
            d.add(Txt.wrapped(t("password.help"), Theme.MUTED));
            var input = d.text("password", t("field.password"), t("field.password.tip"), value[0], 64,
                    v -> value[0] = v, () -> value[0].isEmpty() ? t("invalid.password_empty") : null);
            if (!shown[0]) {
                input.box().setFormatter((text, at) -> net.minecraft.util.FormattedCharSequence
                        .forward("*".repeat(text.length()), net.minecraft.network.chat.Style.EMPTY));
            }
            d.add(Ui.button("password-show", t(shown[0] ? "hide" : "show"), Icon.EYE, Btn.Style.GHOST, accent, () -> {
                shown[0] = !shown[0];
                d.rebuild();
            }));
        }, () -> send(dialog[0].revision, new ServiceAction.SetPassword(value[0]), dialog[0])).model(() -> value[0]);
        dialog[0].revision = view.revision();
        open(dialog[0]);
    }
}
