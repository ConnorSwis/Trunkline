package dev.trunkline.client.ui;

import net.minecraft.network.chat.Component;

/** One choice of a dropdown or device picker. */
public record Option(String value, Component label, Icon icon) {
    public Option(String value, Component label) {
        this(value, label, null);
    }
}
