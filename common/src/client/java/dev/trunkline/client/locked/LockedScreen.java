package dev.trunkline.client.locked;

import dev.trunkline.client.ui.Btn;
import dev.trunkline.client.ui.Icon;
import dev.trunkline.client.ui.IconView;
import dev.trunkline.client.ui.TextInput;
import dev.trunkline.client.ui.Theme;
import dev.trunkline.client.ui.Txt;
import dev.trunkline.client.ui.Ui;
import dev.trunkline.mod.gui.LockedPackets;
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
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.util.FormattedCharSequence;
import org.lwjgl.glfw.GLFW;

/**
 * A device with a password, before it has been typed: the block's name, the password and nothing else. The server
 * checks it and then opens the screen which was asked for.
 */
public final class LockedScreen extends BaseOwoScreen<FlowLayout> {
    private static final int ACCENT = 0xFFD8A24A;
    private static final int WIDTH = 180;

    private LockedPackets.Locked state;
    private boolean shown;
    private String typed = "";
    private TextInput input;
    private Txt message;
    private Btn unlock;

    LockedScreen(LockedPackets.Locked state) {
        super(Component.translatable(state.block()));
        this.state = state;
    }

    net.minecraft.core.BlockPos pos() {
        return state.pos();
    }

    void update(LockedPackets.Locked next) {
        state = next;
        if (message == null) return;
        // A wrong password is typed again from the start.
        if (!next.message().isEmpty()) {
            typed = "";
            input.box().setValue("");
        }
        say();
    }

    private void say() {
        boolean blocked = state.tries() == 0;
        var text = blocked ? Theme.t("locked.rate_limited")
                : state.message().equals("wrong") ? Theme.t("locked.wrong", state.tries())
                : Theme.t("locked.prompt");
        message.text(text);
        input.invalid(!state.message().isEmpty() || blocked);
        unlock.enabled(!typed.isEmpty());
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
        var panel = Containers.verticalFlow(Sizing.fixed(WIDTH + 2 * Theme.PAD), Sizing.content());
        panel.surface(Theme.framed(Theme.WINDOW, Theme.BORDER));
        panel.padding(Insets.of(Theme.PAD));
        panel.gap(Theme.GAP);
        panel.horizontalAlignment(HorizontalAlignment.CENTER);
        panel.child(new IconView(Icon.LOCK, 0xFFFFFFFF, Theme.shade(ACCENT, 0.55f)));
        panel.child(Txt.wrapped(title, Theme.TEXT).centred());
        message = Txt.wrapped(Theme.t("locked.prompt"), Theme.MUTED).centred();
        panel.child(message);

        var line = Ui.row();
        var words = Ui.stretch();
        input = new TextInput("password", typed, LockedPackets.MAX_PASSWORD, Theme.t("locked.hint"), value -> {
            typed = value;
            if (unlock != null) unlock.enabled(!value.isEmpty());
        });
        input.box().setFormatter((text, at) -> FormattedCharSequence.forward(
                shown ? text : "\u2022".repeat(text.length()), Style.EMPTY));
        words.child(input.component());
        line.child(words);
        var eye = Ui.iconButton("show", Icon.EYE, Theme.t("locked.show"), () -> shown = !shown);
        line.child(eye);
        panel.child(line);

        unlock = Ui.button("unlock", Theme.t("locked.unlock"), null, Btn.Style.PRIMARY, ACCENT, this::submit);
        unlock.horizontalSizing(Sizing.fill(100));
        panel.child(unlock);
        if (!state.skipKey().isEmpty()) {
            var skip = Ui.button("skip", Component.translatable(state.skipKey()), null, Btn.Style.NORMAL, ACCENT,
                    () -> ClientPlatform.get().send(new LockedPackets.Unlock(state.pos(), "", true)));
            skip.horizontalSizing(Sizing.fill(100));
            panel.child(skip);
        }
        root.child(panel);
        say();
    }

    @Override
    protected void init() {
        super.init();
        // Only a mounted tree has a focus handler: asked for in build, the screen would fail to open at all.
        if (!invalid && uiAdapter != null) {
            uiAdapter.rootComponent.focusHandler().focus(input.box(),
                    io.wispforest.owo.ui.core.Component.FocusSource.KEYBOARD_CYCLE);
        }
    }

    private void submit() {
        if (typed.isEmpty()) return;
        ClientPlatform.get().send(new LockedPackets.Unlock(state.pos(), typed, false));
    }

    @Override
    public boolean keyPressed(int key, int scan, int modifiers) {
        if (key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER) {
            submit();
            return true;
        }
        return super.keyPressed(key, scan, modifiers);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
