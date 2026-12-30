package dev.trunkline.client.ui;

import io.wispforest.owo.ui.base.BaseComponent;
import io.wispforest.owo.ui.core.OwoUIDrawContext;
import io.wispforest.owo.ui.core.Sizing;

/** A thin bar showing how much of something is used, from 0 to 1. The words beside it say the same. */
public final class Bar extends BaseComponent {
    private final float fraction;
    private final int colour;

    public Bar(float fraction, int colour) {
        this.fraction = Math.clamp(fraction, 0, 1);
        this.colour = colour;
        sizing(Sizing.fill(100), Sizing.fixed(4));
    }

    @Override
    public void draw(OwoUIDrawContext context, int mouseX, int mouseY, float partialTicks, float delta) {
        context.fill(x, y, x + width, y + height, Theme.FIELD);
        int filled = Math.round(width * fraction);
        if (fraction > 0) filled = Math.max(1, filled);
        context.fill(x, y, x + filled, y + height, colour);
    }
}
