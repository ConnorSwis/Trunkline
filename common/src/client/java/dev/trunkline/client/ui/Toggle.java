package dev.trunkline.client.ui;

import io.wispforest.owo.ui.core.OwoUIDrawContext;
import io.wispforest.owo.ui.core.Sizing;
import java.util.function.Consumer;
import net.minecraft.client.Minecraft;

/** An on/off switch which also says On or Off. */
public final class Toggle extends Widget {
    private boolean on;
    private final int accent;
    private final Consumer<Boolean> changed;

    public Toggle(boolean on, int accent, Consumer<Boolean> changed) {
        this.on = on;
        this.accent = accent;
        this.changed = changed;
    }

    public boolean on() {
        return on;
    }

    @Override
    protected net.minecraft.network.chat.Component narrationValue() {
        return Theme.t(on ? "on" : "off");
    }

    @Override
    protected void press(double x, double y) {
        on = !on;
        changed.accept(on);
    }

    @Override
    protected int determineHorizontalContentSize(Sizing sizing) {
        return 26 + 6 + 20;
    }

    @Override
    public void draw(OwoUIDrawContext context, int mouseX, int mouseY, float partialTicks, float delta) {
        Theme.rounded(context, x, y + 2, 26, 12, !enabled ? 0xFF2B3240 : on ? Theme.shade(accent, isHovered() ? 0.85f : 0.7f)
                : isHovered() ? 0xFF4A556A : 0xFF3A4356);
        Theme.rounded(context, x + (on ? 16 : 2), y + 4, 8, 8, enabled ? Theme.TEXT : Theme.OFF);
        context.drawString(Minecraft.getInstance().font, Theme.t(on ? "on" : "off"), x + 31, y + 4,
                on && enabled ? Theme.TEXT : Theme.MUTED, false);
    }
}
