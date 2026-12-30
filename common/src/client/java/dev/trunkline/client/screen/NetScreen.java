package dev.trunkline.client.screen;

import static dev.trunkline.client.ui.Theme.t;

import dev.trunkline.client.ui.Btn;
import dev.trunkline.client.ui.Dialog;
import dev.trunkline.client.ui.Icon;
import dev.trunkline.client.ui.KitScreen;
import dev.trunkline.client.ui.Pill;
import dev.trunkline.client.ui.TextInput;
import dev.trunkline.client.ui.Theme;
import dev.trunkline.client.ui.Txt;
import dev.trunkline.client.ui.Ui;
import dev.trunkline.client.ui.Widget;
import dev.trunkline.core.router.RouterState;
import dev.trunkline.mod.gui.screen.Attached;
import dev.trunkline.mod.gui.screen.DeviceRow;
import dev.trunkline.mod.gui.screen.Health;
import dev.trunkline.mod.gui.screen.ScreenAction;
import dev.trunkline.mod.gui.screen.ScreenPackets;
import dev.trunkline.mod.gui.screen.ScreenView;
import dev.trunkline.platform.ClientPlatform;
import io.wispforest.owo.ui.core.OwoUIDrawContext;
import io.wispforest.owo.ui.core.Sizing;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Locale;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;

/** A screen showing a typed view of a device and sending typed actions back. */
public abstract class NetScreen<V extends ScreenView> extends KitScreen {
    /** What to do when the server has answered; answers come in the order of the actions. */
    private record Pending(Dialog dialog, Runnable undo) {
    }

    protected V view;
    private final ArrayDeque<Pending> pending = new ArrayDeque<>();

    protected NetScreen(V view, int accent) {
        super(Component.empty(), accent, "overview");
        this.view = view;
    }

    public V view() {
        return view;
    }

    public BlockPos pos() {
        return view.pos();
    }

    @Override
    protected BlockPos device() {
        return view.pos();
    }

    @SuppressWarnings("unchecked")
    void update(ScreenView next) {
        if (next.getClass() != view.getClass()) return;
        var before = view;
        view = (V) next;
        if (Counters.only(before, view, page())) updateLive();
        else refresh();
    }

    void answer(ScreenPackets.Answer answer) {
        if (answer.close()) {
            Minecraft.getInstance().setScreen(null);
            if (Minecraft.getInstance().player != null) {
                Minecraft.getInstance().player.displayClientMessage(Component.translatable(answer.key()), true);
            }
            return;
        }
        var waiting = pending.poll();
        var text = Component.translatable(answer.key(), answer.detail());
        var dialog = waiting == null ? null : waiting.dialog();
        if (answer.ok()) {
            if (dialog != null && dialog == dialog()) closeDialog();
            toast(text, true, waiting == null ? null : waiting.undo());
        } else {
            boolean open = dialog != null && dialog == dialog();
            if (open && !(dialog.byIndex && answer.key().equals("gui.trunkline.error.stale"))) {
                if (!dialog.byIndex) dialog.revision = view.revision();
                dialog.error(text);
            } else {
                // The entry the form was opened on may be elsewhere now: saving again would overwrite another.
                if (open) closeDialog();
                toast(text, false, null);
            }
        }
        // A control shows what was clicked until it is rebuilt: after an answer it shows what the device says, also
        // when the view which comes with it differs only in counters.
        refresh();
    }

    private void send(int revision, ScreenAction action, Pending then) {
        pending.add(then);
        ClientPlatform.get().send(new ScreenPackets.Act(view.pos(), revision, action));
    }

    /** A change made straight from a list or a card. */
    protected void send(ScreenAction action) {
        send(view.revision(), action, new Pending(null, null));
    }

    /** A removal: the answer offers to undo it for a few seconds. */
    protected void sendUndoable(ScreenAction action, ScreenAction... inverse) {
        sendUndoable(view.revision(), action, inverse);
    }

    /**
     * The same for a removal by position which was asked about first: {@code revision} is what the list looked like
     * when the player picked the entry, so that a list which changed since is refused, not removed from.
     */
    protected void sendUndoable(int revision, ScreenAction action, ScreenAction... inverse) {
        send(revision, action, new Pending(null, () -> {
            for (int i = 0; i < inverse.length; i++) {
                // Each step is a change of its own, so each is based on one revision more.
                send(view.revision() + i, inverse[i], new Pending(null, null));
            }
        }));
    }

    /** The save of a dialog, based on what the player saw when it was opened. */
    protected void sendDialog(Dialog dialog, ScreenAction action) {
        send(dialog.revision, action, new Pending(dialog, null));
    }

    protected Dialog openDialog(Dialog dialog) {
        dialog.revision = view.revision();
        open(dialog);
        return dialog;
    }

    @Override
    public void removed() {
        super.removed();
        if (ClientPlatform.get().canSend(ScreenPackets.Act.TYPE)) {
            ClientPlatform.get().send(new ScreenPackets.Act(view.pos(), view.revision(), new ScreenAction.Close()));
        }
    }

    // ---- shared pieces ----

    static Component message(Health.Msg msg) {
        Object[] args = msg.args().stream()
                .map(a -> a.startsWith("@") ? (Object) Component.translatable(a.substring(1)) : a).toArray();
        return Component.translatable(msg.key(), args);
    }

    @Override
    protected Component sentence() {
        return message(view.health().sentence());
    }

    @Override
    protected Pill pill() {
        return switch (view.health().level()) {
            case ONLINE -> new Pill(t("pill.online"), Icon.CHECK, Theme.GOOD);
            case ATTENTION -> new Pill(t("pill.attention"), Icon.WARN, Theme.WARN);
            case OFF -> new Pill(t("pill.off"), Icon.OFF, Theme.OFF);
        };
    }

    static Component sideName(int side) {
        return t("side." + net.minecraft.core.Direction.from3DDataValue(side).getName().toLowerCase(Locale.ROOT));
    }

    static Component attachedName(Attached attached) {
        return t("attached." + attached.name().toLowerCase(Locale.ROOT));
    }

    static Icon attachedIcon(Attached attached) {
        return switch (attached) {
            case NOTHING -> Icon.OFF;
            case CABLE -> Icon.CABLE;
            case SWITCH -> Icon.SWITCH;
            case ROUTER -> Icon.ROUTER;
            case COMPUTER -> Icon.COMPUTER;
            case ACCESS_POINT, TOWER -> Icon.WIFI;
            case BACKBONE -> Icon.GLOBE;
            case PHONE -> Icon.PHONE;
            case REGISTRY -> Icon.BACK;
            case LOCKER -> Icon.LOCK;
            case TAP -> Icon.EYE;
            case RELAY -> Icon.PLUG;
        };
    }

    /** What to call a computer: the owner's name for it, else its own label, else its number. */
    static Component deviceName(DeviceRow device) {
        if (!device.name().isEmpty()) return Component.literal(device.name());
        if (!device.label().isEmpty()) return Component.literal(device.label());
        return switch (device.kind()) {
            case PHONE -> t("device.phone");
            case REGISTRY -> t("device.registry");
            case AWAY -> t("device.away", device.id().substring(12));
            default -> t("device.computer", device.computer());
        };
    }

    static Icon deviceIcon(DeviceRow device) {
        return switch (device.kind()) {
            case PHONE -> Icon.PHONE;
            case WIRELESS -> Icon.WIFI;
            case REGISTRY -> Icon.GLOBE;
            case AWAY -> Icon.OFF;
            case COMPUTER -> Icon.COMPUTER;
        };
    }

    static String bytes(long bytes) {
        if (bytes < 1000) return bytes + " B";
        if (bytes < 1_000_000) return String.format(Locale.ROOT, "%.1f kB", bytes / 1000.0);
        return String.format(Locale.ROOT, "%.1f MB", bytes / 1_000_000.0);
    }

    static Component joined(Component... parts) {
        var out = Component.empty();
        Arrays.stream(parts).forEach(p -> {
            if (!out.getSiblings().isEmpty()) out.append(" \u00B7 ");
            out.append(p);
        });
        return out;
    }

    /** The reason a name cannot be used, or null. */
    static Component nameProblem(String value) {
        if (value.strip().length() > RouterState.MAX_NAME) return t("invalid.name_long", RouterState.MAX_NAME);
        if (value.chars().anyMatch(c -> Character.isISOControl(c) || c == 0xA7)) return t("invalid.name_chars");
        return null;
    }

    protected void nameDialog(String title, String current) {
        var value = new String[] { current };
        var dialog = new Dialog[1];
        dialog[0] = new Dialog(t(title), t("save"), d -> d.text("name", t("field.name"), t("field.name.tip"),
                value[0], RouterState.MAX_NAME, v -> value[0] = v, () -> nameProblem(value[0])),
                () -> sendDialog(dialog[0], new ScreenAction.SetName(value[0])))
                .model(() -> value[0]);
        openDialog(dialog[0]);
    }

    /** Set, change or remove the password programs need to configure the device. */
    protected void passwordDialog() {
        passwordDialog("password.title", "password.help", ScreenAction.SetPassword::new);
    }

    /** A dialog which asks for a password and sends it as {@code action} makes it. */
    protected void passwordDialog(String title, String help,
            java.util.function.Function<String, ScreenAction> action) {
        var value = new String[] { "" };
        var shown = new boolean[1];
        var dialog = new Dialog[1];
        dialog[0] = new Dialog(t(title), t("save"), d -> {
            d.add(Txt.wrapped(t(help), Theme.MUTED));
            TextInput input = d.text("password", t("field.password"), t("field.password.tip"), value[0], 64,
                    v -> value[0] = v, () -> value[0].isEmpty() ? t("invalid.password_empty") : null);
            if (!shown[0]) {
                input.box().setFormatter((text, at) -> net.minecraft.util.FormattedCharSequence
                        .forward("*".repeat(text.length()), net.minecraft.network.chat.Style.EMPTY));
            }
            d.add(Ui.button("password-show", t(shown[0] ? "hide" : "show"), Icon.EYE, Btn.Style.GHOST, accent, () -> {
                shown[0] = !shown[0];
                d.rebuild();
            }));
        }, () -> sendDialog(dialog[0], action.apply(value[0]))).model(() -> value[0]);
        openDialog(dialog[0]);
    }

    protected void passwordSection(io.wispforest.owo.ui.container.FlowLayout body, boolean set) {
        var card = Ui.card();
        var row = Ui.row();
        var words = Ui.stretch();
        words.child(Txt.line(t("password.title"), Theme.TEXT).horizontalSizing(Sizing.fill(100)));
        words.child(Txt.line(t(set ? "password.on" : "password.off"), set ? Theme.GOOD : Theme.MUTED)
                .horizontalSizing(Sizing.fill(100)));
        row.child(words);
        row.child(Ui.button("password-edit", t(set ? "change" : "set"), Icon.LOCK, Btn.Style.NORMAL, accent,
                this::passwordDialog));
        if (set) {
            row.child(Ui.iconButton("password-remove", Icon.TRASH, t("password.remove"),
                    () -> confirm(t("password.remove"), t("password.remove.text"), t("remove"),
                            () -> send(new ScreenAction.SetPassword("")))));
        }
        if (set) {
            var lock = Ui.button("lock-now", t("locked.lock_now"), Icon.LOCK, Btn.Style.GHOST, accent,
                    () -> send(new ScreenAction.LockNow()));
            row.child(lock);
        }
        card.child(row);
        body.child(card);
        body.child(dev.trunkline.client.Controls.keepCard(view.pos(), accent));
    }

    /** Who controls the device has changed. */
    public void controlChanged() {
        refresh();
    }

    /** One side of a block in the picture of its surroundings. */
    static final class SideCard extends Widget {
        private final Icon icon;
        private final Component title;
        private final Component line;
        private final boolean linked;
        private final int accent;
        private final Runnable action;
        private static final int HEIGHT = 34;
        /** What the port moves now, or nothing; asked on every frame. */
        private java.util.function.Supplier<Component> rate;
        private java.util.function.Supplier<net.minecraft.world.item.ItemStack> art;

        SideCard rate(java.util.function.Supplier<Component> rate) {
            this.rate = rate;
            return this;
        }

        SideCard art(java.util.function.Supplier<net.minecraft.world.item.ItemStack> art) {
            this.art = art;
            return this;
        }

        boolean linked() {
            return linked;
        }

        SideCard(Icon icon, Component title, Component line, boolean linked, int accent, Runnable action) {
            this.icon = icon;
            this.title = title;
            this.line = line;
            this.linked = linked;
            this.accent = accent;
            this.action = action;
            sizing(Sizing.fill(100), Sizing.fixed(HEIGHT));
            tooltip(joined(title, line));
            if (action == null) enabled(false);
        }

        @Override
        protected void press(double x, double y) {
            if (action != null) action.run();
        }

        @Override
        public void draw(OwoUIDrawContext context, int mouseX, int mouseY, float partialTicks, float delta) {
            Theme.framed(context, x, y, width, height, isHovered() ? Theme.CARD_HOVER : linked ? Theme.CARD : 0xFF161B24,
                    linked ? Theme.shade(accent, 0.75f) : Theme.BORDER);
            var font = Minecraft.getInstance().font;
            int text = x + 5;
            int room = width - 8;
            if (art != null) {
                dev.trunkline.client.ui.DeviceArt.draw(context, art.get(), icon, accent, x + 17, y + height / 2, 1.5f);
                draw(context, font, title, x + 32, y + 8, width - 35, Theme.TEXT);
                draw(context, font, line, x + 32, y + 19, width - 35, Theme.MUTED);
                return;
            }
            if (width >= 64) {
                icon.draw(context, x + 4, y + (height - Icon.SIZE) / 2, linked ? accent : 0xFF667187);
                text = x + 19;
                room = width - 22;
            }
            var moving = rate == null || !linked ? null : rate.get();
            if (moving != null) {
                draw(context, font, title, text, y + 3, room, Theme.TEXT);
                draw(context, font, line, text, y + 13, room, Theme.MUTED);
                draw(context, font, moving, text, y + 23, room, accent);
                return;
            }
            // A long name takes two lines; only what is left after those is cut off.
            var lines = font.getSplitter().splitLines(title, room, net.minecraft.network.chat.Style.EMPTY);
            int name = linked ? Theme.TEXT : Theme.MUTED;
            if (lines.size() < 2) {
                draw(context, font, title, text, y + 7, room, name);
                draw(context, font, line, text, y + 19, room, Theme.MUTED);
                return;
            }
            draw(context, font, lines.get(0), text, y + 3, room, name);
            var rest = lines.size() == 2 ? lines.get(1) : net.minecraft.network.chat.FormattedText.composite(
                    lines.get(1), net.minecraft.network.chat.FormattedText.of(" "), lines.get(2));
            draw(context, font, rest, text, y + 12, room, name);
            draw(context, font, line, text, y + 22, room, Theme.MUTED);
        }

        private static void draw(OwoUIDrawContext context, net.minecraft.client.gui.Font font,
                net.minecraft.network.chat.FormattedText words, int x, int y, int room, int colour) {
            var shown = words;
            if (font.width(words) > room) {
                shown = net.minecraft.network.chat.FormattedText.composite(
                        font.substrByWidth(words, room - font.width("...")),
                        net.minecraft.network.chat.FormattedText.of("..."));
            }
            context.drawString(font, net.minecraft.locale.Language.getInstance().getVisualOrder(shown), x, y, colour,
                    false);
        }
    }

    /**
     * The block seen from above with what is beside each face: north over west, itself, east, over south. What is
     * above and below takes the two right-hand corners, so that all six fit. {@code cards} are by face (down, up,
     * north, south, west, east). Cables run from the block to every side with something on it.
     */
    static io.wispforest.owo.ui.container.FlowLayout surroundings(SideCard[] cards, Icon self, Component selfName,
            int accent, BlockPos at) {
        var centre = new SideCard(self, selfName, t("this_block"), true, accent, null)
                .art(() -> dev.trunkline.client.ui.LightState.item(at));
        var out = io.wispforest.owo.ui.container.Containers.verticalFlow(Sizing.fill(100), Sizing.content());
        out.gap(5);
        out.child(cardRow(null, cards[2], cards[1]));
        out.child(cardRow(cards[4], centre, cards[5]));
        out.child(cardRow(null, cards[3], cards[0]));
        out.surface((context, c) -> wires(context, cards, centre, accent));
        return out;
    }

    /** Behind the cards, in the gaps between them. */
    private static void wires(OwoUIDrawContext g, SideCard[] cards, SideCard centre, int accent) {
        g.drawManaged(() -> {
            int midY = centre.y() + centre.height() / 2;
            for (int face = 0; face < 6; face++) {
                var card = cards[face];
                if (card == null || !card.linked()) continue;
                int colour = Theme.shade(accent, 0.9f);
                int cardY = card.y() + card.height() / 2;
                switch (face) {
                    case 4 -> Diagrams.wire(g, card.x() + card.width(), centre.x(), midY, colour, true, false);
                    case 5 -> Diagrams.wire(g, centre.x() + centre.width(), card.x(), midY, colour, true, false);
                    case 2, 3 -> {
                        int x = centre.x() + centre.width() / 2;
                        int from = face == 2 ? card.y() + card.height() : centre.y() + centre.height();
                        int to = face == 2 ? centre.y() : card.y();
                        g.fill(x - 1, from, x + 1, to, colour);
                    }
                    default -> {
                        // Above and below: round the corner through the gap beside the block.
                        int x = centre.x() + centre.width() + (face == 1 ? 3 : 6);
                        int y = midY + (face == 1 ? -8 : 8);
                        g.fill(centre.x() + centre.width(), y - 1, x, y + 1, colour);
                        g.fill(x - 1, Math.min(y, cardY), x + 1, Math.max(y, cardY) + 1, colour);
                        Diagrams.wire(g, x, card.x(), cardY, colour, true, false);
                    }
                }
            }
        });
    }

    private static io.wispforest.owo.ui.container.FlowLayout cardRow(SideCard... cells) {
        var row = Ui.row();
        row.gap(10);
        for (var cell : cells) {
            var holder = io.wispforest.owo.ui.container.Containers.verticalFlow(Sizing.expand(33),
                    Sizing.fixed(SideCard.HEIGHT));
            if (cell != null) holder.child(cell);
            row.child(holder);
        }
        return row;
    }
}
