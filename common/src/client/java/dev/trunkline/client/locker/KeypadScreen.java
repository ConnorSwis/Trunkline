package dev.trunkline.client.locker;

import dev.trunkline.client.ui.Btn;
import dev.trunkline.client.ui.Theme;
import dev.trunkline.client.ui.Txt;
import dev.trunkline.client.ui.Ui;
import dev.trunkline.mod.locker.LockerAction;
import dev.trunkline.mod.locker.LockerPackets;
import dev.trunkline.mod.locker.LockerView;
import dev.trunkline.platform.ClientPlatform;
import io.wispforest.owo.ui.base.BaseOwoScreen;
import io.wispforest.owo.ui.container.Containers;
import io.wispforest.owo.ui.container.FlowLayout;
import io.wispforest.owo.ui.core.HorizontalAlignment;
import io.wispforest.owo.ui.core.Insets;
import io.wispforest.owo.ui.core.OwoUIAdapter;
import io.wispforest.owo.ui.core.Sizing;
import io.wispforest.owo.ui.core.Surface;
import io.wispforest.owo.ui.core.VerticalAlignment;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;

/** Four digits, typed or clicked. The fourth sends them. */
public final class KeypadScreen extends BaseOwoScreen<FlowLayout> {
    private static final int ACCENT = 0xFF6AB7A8;
    private static final int KEY = 34;

    private final BlockPos pos;
    /** The owner's screen to go back to, or null. */
    private final LockerScreen back;
    private final StringBuilder typed = new StringBuilder();
    private BigDigits display;
    private Txt message;

    private String notice;
    /** Offers Manage: to the owner and operators, and where there is a password to type. */
    boolean ownerPage;
    /** The owner's page takes this screen's place: no goodbye, which would end its session. */
    boolean replaced;

    KeypadScreen(BlockPos pos, String notice, LockerScreen back) {
        super(Component.translatable("block.trunkline.pickup_locker"));
        this.pos = pos;
        this.back = back;
        this.notice = notice;
    }

    BlockPos pos() {
        return pos;
    }

    void update(LockerView view) {
        notice = view.message();
        if (message != null) message.text(say(notice));
    }

    private static Component say(String notice) {
        return notice.isEmpty() ? Theme.t("locker.enter") : Theme.t("locker.msg." + notice);
    }

    @Override
    protected OwoUIAdapter<FlowLayout> createAdapter() {
        return OwoUIAdapter.create(this, Containers::verticalFlow);
    }

    @Override
    protected void build(FlowLayout root) {
        root.surface(Surface.flat(0x90000000));
        root.horizontalAlignment(HorizontalAlignment.CENTER);
        root.verticalAlignment(VerticalAlignment.CENTER);
        int width = 3 * KEY + 2 * Theme.GAP;
        var panel = Containers.verticalFlow(Sizing.content(), Sizing.content());
        panel.surface(Theme.framed(Theme.WINDOW, Theme.BORDER));
        panel.padding(Insets.of(Theme.PAD));
        panel.gap(Theme.GAP);
        panel.horizontalAlignment(HorizontalAlignment.CENTER);
        display = new BigDigits(shown(), width, 3);
        panel.child(display);
        message = Txt.wrapped(say(notice), Theme.MUTED).centred();
        message.horizontalSizing(Sizing.fixed(width));
        panel.child(message);
        for (var line : new String[][] { { "1", "2", "3" }, { "4", "5", "6" }, { "7", "8", "9" }, { "<", "0" } }) {
            var row = Ui.group();
            row.gap(Theme.GAP);
            for (var key : line) {
                var button = Ui.button("key-" + key, Component.literal(key), null, Btn.Style.NORMAL, ACCENT,
                        () -> press(key.charAt(0)));
                button.horizontalSizing(Sizing.fixed(KEY));
                row.child(button);
            }
            panel.child(row);
        }
        if (back != null) {
            panel.child(Ui.button("back", Theme.t("locker.back"), null, Btn.Style.NORMAL, ACCENT,
                    () -> minecraft.setScreen(back)));
        } else if (ownerPage) {
            panel.child(Ui.button("owner-page", Theme.t("locker.owner_page"), null, Btn.Style.NORMAL, ACCENT,
                    () -> ClientPlatform.get().send(new LockerPackets.Act(pos, new LockerAction.OwnerPage()))));
        }
        root.child(panel);
    }

    private String shown() {
        return typed.toString() + "-".repeat(4 - typed.length());
    }

    /** A digit, or '<' to rub one out. */
    private void press(char key) {
        if (key == '<') {
            if (!typed.isEmpty()) typed.setLength(typed.length() - 1);
        } else if (typed.length() < 4) {
            typed.append(key);
        }
        if (typed.length() == 4) {
            ClientPlatform.get().send(new LockerPackets.Act(pos, new LockerAction.Code(typed.toString())));
            typed.setLength(0);
            notice = "";
            message.text(say(notice));
        }
        display.text(shown());
    }

    @Override
    public boolean charTyped(char typedChar, int modifiers) {
        if (typedChar >= '0' && typedChar <= '9') {
            press(typedChar);
            return true;
        }
        return super.charTyped(typedChar, modifiers);
    }

    @Override
    public boolean keyPressed(int key, int scan, int modifiers) {
        if (key == GLFW.GLFW_KEY_BACKSPACE) {
            press('<');
            return true;
        }
        return super.keyPressed(key, scan, modifiers);
    }

    /** Esc on the owner's keypad goes back to the six slots, as the Back button does. */
    @Override
    public void onClose() {
        if (back != null) minecraft.setScreen(back);
        else super.onClose();
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    public void removed() {
        super.removed();
        if (back == null && !replaced && ClientPlatform.get().canSend(LockerPackets.Act.TYPE)) {
            ClientPlatform.get().send(new LockerPackets.Act(pos, new LockerAction.Close()));
        }
    }
}
