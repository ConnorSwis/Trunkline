package dev.trunkline.client.ui;

import io.wispforest.owo.ui.container.Containers;
import io.wispforest.owo.ui.container.FlowLayout;
import io.wispforest.owo.ui.core.Sizing;
import io.wispforest.owo.ui.core.VerticalAlignment;
import java.util.function.IntConsumer;
import net.minecraft.network.chat.Component;

/** "Previous, 2 of 5, Next": what a screen which does not scroll shows under a list too long for it. */
public final class Pager {
    private Pager() {
    }

    /** {@code page} counts from 0. The buttons are {@code id + "-back"} and {@code id + "-next"}. */
    public static FlowLayout row(String id, int page, int pages, int accent, IntConsumer turn) {
        var out = Containers.horizontalFlow(Sizing.fill(100), Sizing.fixed(16));
        out.gap(2);
        out.verticalAlignment(VerticalAlignment.CENTER);
        var back = Ui.button(id + "-back", Component.translatable("gui.trunkline.pager.previous"), null,
                Btn.Style.NORMAL, accent, () -> turn.accept(page - 1));
        back.enabled(page > 0);
        var next = Ui.button(id + "-next", Component.translatable("gui.trunkline.pager.next"), null,
                Btn.Style.NORMAL, accent, () -> turn.accept(page + 1));
        next.enabled(page < pages - 1);
        var where = Txt.line(Component.translatable("gui.trunkline.pager.of", page + 1, pages), Theme.MUTED)
                .centred();
        where.horizontalSizing(Sizing.expand());
        out.child(back);
        out.child(where);
        out.child(next);
        return out;
    }
}
