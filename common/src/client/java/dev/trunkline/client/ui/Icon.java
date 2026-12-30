package dev.trunkline.client.ui;

import net.minecraft.resources.ResourceLocation;

/** The pixel art icons; the order is that of scripts/gen_icons.py, which draws them. */
public enum Icon {
    HOME, PLUG, MONITOR, SHIELD, ROUTE, GRAPH, GEAR, PLUS, PENCIL, TRASH, UP, DOWN, COPY, CHECK, WARN, OFF, HELP,
    CLOSE, SEARCH, LOCK, BLOCK, ROUTER, SWITCH, GLOBE, COMPUTER, CABLE, WIFI, PHONE, EYE, BACK, UNDO, RESET;

    public static final int SIZE = 12;
    private static final ResourceLocation ATLAS =
            ResourceLocation.fromNamespaceAndPath("trunkline", "textures/gui/icons.png");

    public void draw(net.minecraft.client.gui.GuiGraphics graphics, int x, int y, int colour) {
        com.mojang.blaze3d.systems.RenderSystem.enableBlend();
        graphics.setColor((colour >> 16 & 255) / 255f, (colour >> 8 & 255) / 255f, (colour & 255) / 255f,
                (colour >>> 24) / 255f);
        graphics.blit(ATLAS, x, y, ordinal() % 8 * SIZE, ordinal() / 8 * SIZE, SIZE, SIZE, 8 * SIZE, 4 * SIZE);
        graphics.setColor(1, 1, 1, 1);
    }
}
