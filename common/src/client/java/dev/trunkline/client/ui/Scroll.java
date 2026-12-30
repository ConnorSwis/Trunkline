package dev.trunkline.client.ui;

import io.wispforest.owo.ui.container.ScrollContainer;
import io.wispforest.owo.ui.core.Component;
import io.wispforest.owo.ui.core.OwoUIDrawContext;
import io.wispforest.owo.ui.core.Sizing;

/** A vertical scroll area whose bar never fades away, and which shades its edge while there is more below. */
public final class Scroll<C extends Component> extends ScrollContainer<C> {
    public Scroll(Sizing horizontal, Sizing vertical, C child) {
        super(ScrollDirection.VERTICAL, horizontal, vertical, child);
        scrollbar((context, x, y, width, height, trackX, trackY, trackWidth, trackHeight, time, direction, active) -> {
            if (!active) return;
            context.fill(trackX, trackY, trackX + trackWidth, trackY + trackHeight, 0xFF2A3242);
            context.fill(x, y, x + width, y + height, 0xFF8C9AB5);
        });
    }

    /** Whether something is still hidden under the bottom edge. */
    public boolean moreBelow() {
        return maxScroll - scrollOffset > 1;
    }

    @Override
    public void draw(OwoUIDrawContext context, int mouseX, int mouseY, float partialTicks, float delta) {
        super.draw(context, mouseX, mouseY, partialTicks, delta);
        if (!moreBelow()) return;
        context.pose().pushPose();
        context.pose().translate(0, 0, 50);
        context.fillGradient(x, y + height - 12, x + width - scrollbarThiccness - 1, y + height, 0x00171C26, 0xF0171C26);
        context.pose().popPose();
    }
}
