package dev.trunkline.client.phone;

import dev.trunkline.client.ui.Btn;
import dev.trunkline.client.ui.DeviceNote;
import dev.trunkline.client.ui.DeviceReset;
import dev.trunkline.client.ui.Icon;
import dev.trunkline.client.ui.Theme;
import dev.trunkline.mod.gui.phone.DeskView;
import dev.trunkline.mod.gui.phone.PhoneAction;
import dev.trunkline.mod.gui.phone.PhonePackets;
import dev.trunkline.mod.gui.phone.PhoneView;
import dev.trunkline.platform.ClientPlatform;
import io.wispforest.owo.ui.base.BaseComponent;
import io.wispforest.owo.ui.container.Containers;
import io.wispforest.owo.ui.container.FlowLayout;
import io.wispforest.owo.ui.core.Insets;
import io.wispforest.owo.ui.core.OwoUIDrawContext;
import io.wispforest.owo.ui.core.Size;
import io.wispforest.owo.ui.core.Sizing;
import io.wispforest.owo.ui.core.Surface;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/** The phone block: a desk telephone with its handset at the side and the same call views as the cellphone. */
public final class DeskPhoneScreen extends PhoneShell {
    private DeskView view;
    private String tab = "keypad";
    private boolean editing;
    private boolean passwording;
    private boolean naming;
    private String hiddenCall = "";
    private String followedCall = "";
    private final Map<String, String> form = new HashMap<>();
    private FlowLayout footerFlow;
    private boolean moreOptions;
    private Parts.Big formSave;
    private dev.trunkline.client.ui.FactsPage facts;
    private int factsNews;

    DeskPhoneScreen(DeskView view) {
        super(Component.empty());
        this.view = view;
        follow();
        seen(view.call());
        callPages.news(view.calls());
    }

    public DeskView view() {
        return view;
    }

    public String pageName() {
        return (String) page();
    }

    private void follow() {
        if (ongoing(view.call())) followedCall = view.call().callId();
    }

    void update(DeskView next) {
        view = next;
        seen(next.call());
        follow();
        if (callPages.news(next.calls())) {
            hiddenCall = "";
            closeSheet();
        }
        navigate();
    }

    private static final Size NOMINAL = Size.of(226, 248);

    @Override
    Size nominalSize() {
        return NOMINAL;
    }

    @Override
    Size deviceSize() {
        return Size.of(Math.min(width - 6, NOMINAL.width()), Math.min(height - 4, NOMINAL.height()));
    }

    @Override
    FlowLayout frame(FlowLayout root, int w, int h) {
        var device = Containers.horizontalFlow(Sizing.fixed(w), Sizing.fixed(h));
        device.surface((context, c) -> {
            Theme.rounded(context, c.x() - 1, c.y() - 1, c.width() + 2, c.height() + 2,
                    Theme.mix(Theme.PHONE, 0xFF5B667C, 0.45f));
            Theme.rounded(context, c.x(), c.y(), c.width(), c.height(), 0xFF0B0D11);
        });
        device.padding(Insets.of(6));
        device.gap(5);
        var side = Containers.verticalFlow(Sizing.fixed(34), Sizing.fill(100));
        side.gap(2);
        side.child(new Handset());
        side.child(new dev.trunkline.client.ui.DeviceArt(
                () -> dev.trunkline.client.ui.LightState.item(view.pos()), Icon.PHONE, Theme.PHONE, 34));
        device.child(side);
        var screen = Containers.verticalFlow(Sizing.expand(), Sizing.fill(100));
        screen.surface((context, c) -> context.fillGradient(c.x(), c.y(), c.x() + c.width(), c.y() + c.height(),
                WALLPAPERS[0][0], WALLPAPERS[0][1]));
        screen.child(new Display());
        device.child(screen);
        root.child(device);
        return screen;
    }

    /**
     * The handset on its coiled cord: in the cradle, or off it and a little to the side while a call is on. It
     * rocks while the phone rings.
     */
    private final class Handset extends BaseComponent {
        Handset() {
            sizing(Sizing.fill(100), Sizing.expand());
        }

        @Override
        public void draw(OwoUIDrawContext context, int mouseX, int mouseY, float partialTicks, float delta) {
            var state = view.call().state();
            boolean off = state.equals("active") || state.equals("dialing");
            boolean ringing = state.equals("ringing_in");
            int shake = ringing ? (int) (net.minecraft.Util.getMillis() / 90 % 2) * 2 - 1 : 0;
            int left = x + 4 + (off ? -3 : 0) + shake, top = y + 4;
            int tall = height - 30;
            context.drawManaged(() -> {
                // The cradle, empty while the handset is off it.
                Theme.sunken(context, x + 2, y + 8, 30, 14);
                Theme.sunken(context, x + 2, y + tall - 18, 30, 14);
                // The grip, with the earpiece and the mouthpiece turned towards the face.
                Theme.raised(context, left, top + 10, 13, tall - 20, 0xFF3A4152);
                context.fill(left + 3, top + 34, left + 5, top + tall - 34, 0xFF4F586C);
                for (int end : new int[] { top, top + tall - 30 }) {
                    Theme.raised(context, left, end, 27, 30, 0xFF454E62);
                    context.fill(left + 3, end + 3, left + 5, end + 27, Theme.PHONE);
                    Theme.rounded(context, left + 8, end + 5, 16, 20, 0xFF2A303D);
                    for (int row = 0; row < 3; row++) {
                        for (int col = 0; col < 3; col++) {
                            context.fill(left + 11 + col * 4, end + 10 + row * 4, left + 13 + col * 4,
                                    end + 12 + row * 4, 0xFF0B0D11);
                        }
                    }
                }
                // The coiled cord, from the mouthpiece down to the body.
                for (int at = 0; at < 22; at += 2) {
                    int swing = (at / 2 % 2) * 5;
                    context.fill(left + 5 + swing, top + tall + at, left + 10 + swing, top + tall + at + 1,
                            0xFF7A849A);
                    context.fill(left + 5 + swing, top + tall + at + 1, left + 10 + swing, top + tall + at + 2,
                            0xFF2A303D);
                }
            });
        }
    }

    /** The status bar, as on the cellphone: this phone's number, whether it can be reached, and the time. */
    private final class Display extends BaseComponent {
        Display() {
            sizing(Sizing.fill(100), Sizing.fixed(22));
        }

        @Override
        public void draw(OwoUIDrawContext context, int mouseX, int mouseY, float partialTicks, float delta) {
            context.fill(x, y, x + width, y + height, 0x99000000);
            var light = dev.trunkline.client.ui.LightState.of(view.pos());
            int start = x + 4;
            if (light != null) {
                Theme.lamp(context, start, y + 5, dev.trunkline.client.ui.LightState.colour(light),
                        light != dev.trunkline.mod.block.Lights.OFF);
                start += 8;
            }
            var number = view.number().isEmpty() ? say("desk.no_number") : lit(view.number());
            Parts.text(context, number, start, y + 3, width - 48, Theme.TEXT);
            var time = lit(timeNow());
            context.drawString(Parts.font(), time, x + width - Parts.font().width(time) - 3, y + 3, Theme.TEXT, false);
            var state = !view.online() ? say("desk.offline") : view.registered() ? say("desk.ready")
                    : say("desk.online");
            Parts.text(context, state, x + 4, y + 13, width - 8, view.online() ? Theme.MUTED : Theme.WARN);
        }
    }

    private boolean callShowing() {
        var call = view.call();
        return call.present() && !call.callId().equals(hiddenCall)
                && (ongoing(call) || call.callId().equals(followedCall));
    }

    @Override
    Object page() {
        if (tab.equals("recents") && !view.manage()) tab = "keypad";
        return callShowing() ? "call" : editing ? "setup-form" : passwording ? "password" : naming ? "name" : tab;
    }

    @Override
    boolean paged() {
        return true;
    }

    @Override
    Object bodyKey() {
        return switch (pageName()) {
            case "call" -> List.of(view.call().timeless(), view.calls(), view.busy());
            case "recents" -> List.of(view.recents(), view.manage());
            case "setup" -> List.of(view.manage(), view.passwordSet(), view.number(), view.domain(), view.exchange(),
                    view.account(), view.registered(), view.online(), view.signup());
            case "keypad" -> List.of(ongoing(view.call()), view.number().isEmpty(), view.manage(), view.online(),
                    view.recents().isEmpty() ? "" : view.recents().getFirst().peer());
            case "password" -> List.of(view.manage(), view.passwordSet(),
                    dev.trunkline.client.Controls.of(view.pos()));
            case "facts" -> factsNews;
            default -> "form";
        };
    }

    @Override
    void buildHeader(FlowLayout header) {
        var page = pageName();
        boolean back = page.equals("call") || page.equals("setup-form") || page.equals("password")
                || page.equals("name");
        // In the header, so that the setup page needs no more room for it.
        if (page.equals("setup") && view.manage()) {
            var reset = new Parts.Mini(Parts.Art.of(Icon.RESET), DeviceReset.label(),
                    () -> confirm(DeviceReset.warning(), DeviceReset.label(),
                            () -> DeviceReset.send(this, view.pos())));
            reset.id("reset-device");
            var rename = new Parts.Mini(Parts.Art.of(Icon.PENCIL), dev.trunkline.client.ui.Theme.t("device_name"),
                    () -> {
                        form.put("device-name", DeviceNote.name(view.pos()));
                        naming = true;
                        navigate();
                    });
            rename.id("device-name");
            title(header, titleOf(page), back, rename, reset);
        } else {
            title(header, titleOf(page), back);
        }
    }

    /** The phone's own name stands over its first pages. */
    private Component titleOf(String page) {
        var name = DeviceNote.name(view.pos());
        return !name.isEmpty() && (page.equals("keypad") || page.equals("setup")) ? Component.literal(name)
                : say("desk.title." + page);
    }

    private void namePage(FlowLayout body) {
        field(body, "device-name", dev.trunkline.client.ui.Theme.t("field.name"),
                dev.trunkline.client.ui.Theme.t("device_name.tip"), form,
                dev.trunkline.core.router.RouterState.MAX_NAME, dev.trunkline.client.ui.Theme.t("device_name.none"),
                null);
        pin(button("save-name", say("save"), Icon.CHECK, Btn.Style.NORMAL, () -> {
            DeviceNote.rename(view.pos(), form.getOrDefault("device-name", ""));
            naming = false;
            navigate();
        }));
    }

    /** Why the light is red or blue, under the title. */
    @Override
    void buildSubheader(FlowLayout subheader) {
        DeviceNote.banner(subheader, view.pos());
    }

    @Override
    public void tick() {
        super.tick();
        if (facts != null && pageName().equals("facts")) facts.tick();
        // The sentence takes room from the page, which is laid out again for what is left.
        DeviceNote.tick(view.pos(), () -> {
            rebuildSubheader();
            rebuildBody();
        });
    }

    @Override
    Component help() {
        return say("desk.help." + pageName());
    }

    @Override
    void buildFooter(FlowLayout footer) {
        footerFlow = footer;
        var page = pageName();
        if (page.equals("call")) return;
        if (page.equals("setup-form")) {
            // In the footer, so that neither button is ever cut off below the fields.
            formSave = big("save", Parts.Art.of(Icon.CHECK), say("save"), GREEN, this::saveNumber);
            formSave.enabled(!form.getOrDefault("cfg-number", "").isBlank());
            var cancel = button("cancel", Theme.t("cancel"), null, Btn.Style.NORMAL, this::pressBack);
            footer.child(columns(cancel, formSave));
            return;
        }
        var row = line();
        row.gap(2);
        // Who called is the owner's business: others have no recents tab.
        for (var name : view.manage() ? List.of("keypad", "recents", "setup") : List.of("keypad", "setup")) {
            var button = new Btn(say("desk.tab." + name), null, Btn.Style.NORMAL, ACCENT, () -> {
                tab = name;
                passwording = false;
                naming = false;
                navigate();
            }).selected(name.equals(tab));
            button.id("tab-" + name);
            button.horizontalSizing(Sizing.fill(100));
            // Room by the length of the word; Facts stands beside them.
            var holder = Containers.verticalFlow(Sizing.expand(name.equals("setup") ? 36 : 32), Sizing.content());
            holder.child(button);
            row.child(holder);
        }
        var about = new Btn(Theme.t("page.facts"), null, Btn.Style.NORMAL, ACCENT, () -> {
            if (facts == null) {
                facts = new dev.trunkline.client.ui.FactsPage(view.pos(), Theme.PHONE, () -> {
                    factsNews++;
                    rebuildBody();
                });
            }
            facts.open();
            tab = "facts";
            passwording = false;
            naming = false;
            navigate();
        }).selected(tab.equals("facts"));
        about.id("tab-facts");
        about.horizontalSizing(Sizing.fill(100));
        var last = Containers.verticalFlow(Sizing.fixed(font.width(Theme.t("page.facts")) + 8), Sizing.content());
        last.child(about);
        row.child(last);
        footer.child(row);
    }

    @Override
    boolean goBack() {
        if (callShowing()) {
            hiddenCall = view.call().callId();
            navigate();
            return true;
        }
        if (passwording) {
            passwording = false;
            navigate();
            return true;
        }
        if (naming) {
            naming = false;
            navigate();
            return true;
        }
        if (editing) {
            editing = false;
            navigate();
            return true;
        }
        return false;
    }

    @Override
    void buildBody(FlowLayout body) {
        switch (pageName()) {
            case "call" -> {
                callBody(body, view.call(), "", view.calls());
                if (view.busy()) body.child(words(say("desk.busy"), Theme.WARN).centred());
            }
            case "keypad" -> {
                Parts.Big back = null;
                if (ongoing(view.call())) {
                    back = big("return-call", Parts.Art.of(Icon.PHONE), say("home.return_call"), GREEN, () -> {
                        hiddenCall = "";
                        navigate();
                    });
                }
                // The sentence under the title says what is wrong; the page does not say it twice.
                boolean noted = DeviceNote.text(view.pos()) != null;
                boolean told = noted || !view.online() || view.number().isEmpty();
                if (!noted && !view.online()) body.child(words(say("desk.offline.tip"), Theme.WARN));
                else if (!noted && view.number().isEmpty() && view.manage()) {
                    body.child(button("keypad-get-number", say("desk.unnumbered"), null, Btn.Style.PRIMARY, () -> {
                        tab = "setup";
                        navigate();
                    }));
                } else if (!noted && view.number().isEmpty()) {
                    body.child(words(say("desk.unnumbered.other"), Theme.MUTED));
                }
                keypad(body, form, back);
                // The last call is under Recents too, so it only stands here when there is room for it.
                if (!told && back == null) redial(body, view.recents());
            }
            case "recents" -> {
                if (view.recents().isEmpty()) {
                    body.child(empty(Icon.PHONE, say("recent.empty"), say("desk.recent.tip")));
                    return;
                }
                for (var recent : view.recents()) {
                    var row = recentRow(recent, () -> {
                        hiddenCall = "";
                        send(new PhoneAction.Dial(recent.peer()));
                    });
                    row.tooltip(say("phone.tap_to_call", lit(recent.peer())));
                    body.child(row);
                }
                if (view.manage()) {
                    pin(button("clear-recents", say("recent.clear"), Icon.TRASH, Btn.Style.NORMAL,
                            () -> confirm(say("recent.clear.confirm"), say("delete"),
                                    () -> send(new PhoneAction.ClearRecents()))));
                }
            }
            case "setup" -> setupPage(body);
            case "password" -> passwordPage(body);
            case "name" -> namePage(body);
            case "facts" -> facts.build(body, 2, 3);
            default -> setupForm(body);
        }
    }

    private void setupPage(FlowLayout body) {
        var card = card();
        card.child(words(view.number().isEmpty() ? say("number.none")
                : lit(view.number() + (view.domain().isEmpty() ? "" : "@" + view.domain())), Theme.TEXT).centred());
        card.child(words(say(view.registered() ? "number.registered" : view.online() ? "number.direct"
                : "number.offline"), view.registered() ? Theme.GOOD : Theme.MUTED).centred());
        // The owner of a phone without a number is told so by the status bar, and the form needs the room.
        if (!view.manage() || !view.number().isEmpty()) body.child(card);
        if (!view.manage()) {
            body.child(words(say("desk.readonly"), Theme.MUTED));
            return;
        }
        boolean unnumbered = view.number().isEmpty();
        if (unnumbered) getNumber(body);
        var edit = button("edit-number", say(unnumbered ? "number.manual" : "number.change"),
                unnumbered ? null : Icon.PENCIL, Btn.Style.NORMAL, () -> {
                    moreOptions = false;
                    form.put("cfg-number", view.number());
                    form.put("cfg-domain", view.domain());
                    form.put("cfg-exchange", view.exchange());
                    form.put("cfg-account", view.account());
                    form.put("cfg-password", "");
                    editing = true;
                    navigate();
                });
        var password = button("open-password", say("desk.password.open"), null, Btn.Style.NORMAL, () -> {
            passwording = true;
            navigate();
        });
        password.tooltip(say("desk.password.tip"));
        if (unnumbered) {
            pin(columns(edit, password));
            return;
        }
        pin(edit);
        var remove = button("remove-number", say("number.remove"), Icon.TRASH, Btn.Style.DANGER,
                () -> confirm(say("number.remove.confirm"), say("number.remove"),
                        () -> send(new PhoneAction.RemoveNumber())));
        pin(remove);
        pin(password);
    }

    private void passwordPage(FlowLayout body) {
        masked(field(body, "device-password", say("desk.password"), say("desk.password.tip"), form, 64,
                say(view.passwordSet() ? "desk.password.set" : "optional"), null));
        boolean set = view.passwordSet();
        if (set && view.manage()) {
            body.child(button("lock-now", Theme.t("locked.lock_now"), Icon.LOCK, Btn.Style.NORMAL,
                    () -> send(new PhoneAction.LockDevice())));
        }
        var save = button("set-password", say("desk.password.save"), set ? null : Icon.CHECK, Btn.Style.NORMAL, () -> {
            var password = form.getOrDefault("device-password", "");
            if (password.isEmpty()) return;
            send(new PhoneAction.SetDevicePassword(password), () -> {
                form.remove("device-password");
                rebuildBody();
            }, null);
        });
        var control = dev.trunkline.client.Controls.of(view.pos());
        if (control.owner()) {
            body.child(button("keep", Theme.t(control.keep() ? "keep.button.on" : "keep.button.off"), Icon.LOCK,
                    Btn.Style.NORMAL, () -> dev.trunkline.platform.ClientPlatform.get()
                            .send(new dev.trunkline.mod.gui.ControlPackets.SetKeep(view.pos(), !control.keep()))));
        }
        pin(save);
        if (!set) return;
        var remove = button("remove-password", say("desk.password.remove"), null, Btn.Style.DANGER,
                () -> confirm(say("desk.password.remove.confirm"), say("desk.password.remove"),
                        () -> send(new PhoneAction.SetDevicePassword(""))));
        pin(remove);
    }

    /** A number in one step: name the exchange, press the button, and the password is made up for you. */
    private void getNumber(FlowLayout body) {
        boolean pending = view.signup().equals("pending");
        if (pending || view.signup().isEmpty()) {
            body.child(words(say("desk.get.explain"), Theme.TEXT));
        }
        var get = big("get-number", null, say(pending ? "setup.asking" : "setup.get"), GREEN, () -> send(
                new PhoneAction.SignUp(form.getOrDefault("signup-exchange", "").strip(), "")));
        field(body, "signup-exchange", say("setup.exchange"), say("setup.exchange.tip"), form, 128,
                say("setup.exchange.hint"), v -> get.enabled(!pending && !v.isBlank()));
        get.enabled(!pending && !form.getOrDefault("signup-exchange", "").isBlank());
        // Why it did not work stands right above the button.
        if (!pending && !view.signup().isEmpty()) {
            alert(message("gui.trunkline.cell.signup." + view.signup()));
        }
        pin(get);
    }

    private void setupForm(FlowLayout body) {
        if (moreOptions) {
            field(body, "cfg-domain", say("field.domain"), say("field.domain.tip"), form, 128, say("optional"), null);
            field(body, "cfg-account", say("field.account"), say("field.account.tip"), form, 32, say("optional"), null);
            body.child(button("less-options", say("desk.back_fields"), null, Btn.Style.GHOST, () -> {
                moreOptions = false;
                rebuildBody();
            }));
            return;
        }
        if (DeviceNote.text(view.pos()) == null) body.child(words(say("desk.manual.explain"), Theme.MUTED));
        field(body, "cfg-number", say("field.number"), say("number.field.tip"), form, 32, say("number.hint"),
                v -> formSave.enabled(!v.isBlank()));
        field(body, "cfg-exchange", say("setup.exchange"), say("setup.exchange.tip"), form, 128, say("optional"), null);
        masked(field(body, "cfg-password", say("field.password"), say("field.password.tip"), form, 128, say("desk.keep"),
                null));
        body.child(button("more-options", say("desk.more"), null, Btn.Style.GHOST, () -> {
            moreOptions = true;
            rebuildBody();
        }));
    }

    private void saveNumber() {
        send(new PhoneAction.SetNumber(form.getOrDefault("cfg-number", "").strip(),
                form.getOrDefault("cfg-domain", ""), form.getOrDefault("cfg-exchange", ""),
                form.getOrDefault("cfg-account", ""), form.getOrDefault("cfg-password", "")), () -> {
                    editing = false;
                    navigate();
                }, null);
    }

    @Override
    List<Pick> pickList() {
        return view.recents().stream().map(PhoneView.RecentRow::peer).distinct().limit(8)
                .map(peer -> new Pick(peer, peer)).toList();
    }

    /** The handset takes its share of the device. */
    @Override
    int toastWidth() {
        return deviceSize().width() - 60;
    }

    /** On the call page it would lie over who is calling. */
    @Override
    boolean toastOnTop() {
        return pageName().equals("call");
    }

    @Override
    void openKeypad() {
        tab = "keypad";
        hiddenCall = view.call().callId();
        navigate();
    }

    @Override
    void submit(String focused) {
        if (editing) saveNumber();
        else if (focused.equals("number")) dial(form);
    }

    @Override
    void send(PhoneAction action, Runnable done, Runnable undo) {
        if (action instanceof PhoneAction.Dial) hiddenCall = "";
        super.send(action, done, undo);
    }

    @Override
    CustomPacketPayload packet(int seq, PhoneAction action) {
        return new PhonePackets.DeskAct(view.pos(), seq, action);
    }

    @Override
    public void removed() {
        super.removed();
        if (ClientPlatform.get().canSend(PhonePackets.DeskAct.TYPE)) {
            ClientPlatform.get().send(new PhonePackets.DeskAct(view.pos(), 0, new PhoneAction.Close()));
        }
    }
}
