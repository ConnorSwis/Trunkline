package dev.trunkline.client.ui;

import io.wispforest.owo.ui.component.Components;
import io.wispforest.owo.ui.component.TextBoxComponent;
import io.wispforest.owo.ui.container.Containers;
import io.wispforest.owo.ui.container.FlowLayout;
import io.wispforest.owo.ui.core.Insets;
import io.wispforest.owo.ui.core.Sizing;
import java.util.function.Consumer;
import net.minecraft.network.chat.Component;

/** A themed text box. The id is on the frame; {@link #box()} is the vanilla box inside. */
public final class TextInput {
    private final FlowLayout frame;
    private final TextBoxComponent box;
    private boolean invalid;

    public TextInput(String id, String value, int maxLength, Component hint, Consumer<String> changed) {
        box = Components.textBox(Sizing.fill(100));
        box.setBordered(false);
        box.verticalSizing(Sizing.fixed(9));
        box.setMaxLength(maxLength);
        box.setTextColor(Theme.TEXT);
        box.setValue(value);
        box.moveCursorToStart(false);
        if (hint != null) box.setHint(hint.copy().withColor(0x6B7589));
        box.onChanged().subscribe(changed::accept);
        frame = Containers.horizontalFlow(Sizing.fill(100), Sizing.fixed(17));
        frame.padding(Insets.of(4, 4, 5, 4));
        frame.surface((context, c) -> Theme.framed(context, c.x(), c.y(), c.width(), c.height(), Theme.FIELD,
                invalid ? Theme.BAD : box.isFocused() ? Theme.TEXT : Theme.BORDER));
        frame.child(box);
        frame.id(id);
        // The box is what has the focus, so it needs a name of its own to be found again after a rebuild.
        box.id(id + "-box");
    }

    public FlowLayout component() {
        return frame;
    }

    public TextBoxComponent box() {
        return box;
    }

    public String value() {
        return box.getValue();
    }

    public void invalid(boolean invalid) {
        this.invalid = invalid;
    }
}
