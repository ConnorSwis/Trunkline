package dev.trunkline.client.ui;

import io.wispforest.owo.ui.base.BaseComponent;
import io.wispforest.owo.ui.core.OwoUIDrawContext;
import io.wispforest.owo.ui.core.Sizing;

/** An icon by itself, optionally on a rounded tile. */
public final class IconView extends BaseComponent {
    private final Icon icon;
    private final int colour;
    private final int tile;

    public IconView(Icon icon, int colour) {
        this(icon, colour, 0);
    }

    public IconView(Icon icon, int colour, int tile) {
        this.icon = icon;
        this.colour = colour;
        this.tile = tile;
        if (tile != 0) sizing(Sizing.fixed(18), Sizing.fixed(18));
    }

    @Override
    protected int determineHorizontalContentSize(Sizing sizing) {
        return Icon.SIZE;
    }

    @Override
    protected int determineVerticalContentSize(Sizing sizing) {
        return Icon.SIZE;
    }

    @Override
    public void draw(OwoUIDrawContext context, int mouseX, int mouseY, float partialTicks, float delta) {
        if (tile != 0) Theme.rounded(context, x, y, width, height, tile);
        icon.draw(context, x + (width - Icon.SIZE) / 2, y + (height - Icon.SIZE) / 2, colour);
    }
}
