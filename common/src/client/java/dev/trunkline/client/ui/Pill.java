package dev.trunkline.client.ui;

import io.wispforest.owo.ui.base.BaseComponent;
import io.wispforest.owo.ui.core.OwoUIDrawContext;
import io.wispforest.owo.ui.core.Sizing;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;

/** The status pill: a colour, an icon and a word, so that the colour is never the only sign. */
public final class Pill extends BaseComponent {
    private final Component label;
    private final Icon icon;
    private final int colour;

    public Pill(Component label, Icon icon, int colour) {
        this.label = label;
        this.icon = icon;
        this.colour = colour;
    }

    public Component label() {
        return label;
    }

    @Override
    protected int determineHorizontalContentSize(Sizing sizing) {
        return Minecraft.getInstance().font.width(label) + Icon.SIZE + 11;
    }

    @Override
    protected int determineVerticalContentSize(Sizing sizing) {
        return 14;
    }

    @Override
    public void draw(OwoUIDrawContext context, int mouseX, int mouseY, float partialTicks, float delta) {
        Theme.framed(context, x, y, width, height, Theme.shade(colour, 0.25f), Theme.shade(colour, 0.7f));
        if (icon == null) Theme.lamp(context, x + 6, y + 5, colour, colour != Theme.LIGHT_OFF);
        else icon.draw(context, x + 3, y + 1, colour);
        context.drawString(Minecraft.getInstance().font, label, x + Icon.SIZE + 6, y + 3, Theme.TEXT, false);
    }
}
