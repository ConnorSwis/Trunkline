package dev.trunkline.client.screen;

import static dev.trunkline.client.ui.Theme.t;

import dev.trunkline.client.ui.Icon;
import dev.trunkline.client.ui.IconView;
import dev.trunkline.client.ui.Theme;
import dev.trunkline.client.ui.Txt;
import dev.trunkline.client.ui.Ui;
import io.wispforest.owo.ui.base.BaseComponent;
import io.wispforest.owo.ui.container.FlowLayout;
import io.wispforest.owo.ui.core.OwoUIDrawContext;
import io.wispforest.owo.ui.core.Sizing;
import java.util.List;
import java.util.function.Supplier;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;

/** Pictures and small pieces of the access point, tower, backbone and network interface screens. */
final class WirelessParts {
    static final int ACCESS_POINT = Theme.ACCESS_POINT;
    static final int TOWER = Theme.TOWER;
    static final int BACKBONE = Theme.BACKBONE;
    static final int NIC = Theme.NIC;

    private WirelessParts() {
    }

    /** A heading line with an icon, a value under it and buttons at the right. */
    static FlowLayout setting(Icon icon, int colour, Component label, Component value, Component tooltip,
            io.wispforest.owo.ui.core.Component... buttons) {
        var card = Ui.card();
        var row = Ui.row();
        row.child(new IconView(icon, colour));
        var words = Ui.stretch();
        words.child(Txt.line(label, Theme.MUTED).horizontalSizing(Sizing.fill(100)));
        words.child(Txt.line(value, Theme.TEXT).horizontalSizing(Sizing.fill(100)));
        if (tooltip != null) words.tooltip(tooltip);
        row.child(words);
        for (var button : buttons) row.child(button);
        card.child(row);
        return card;
    }

    /** One numbered step of a how-to; a finished one carries a tick and says so. */
    static FlowLayout step(int number, Component text, boolean done, boolean current, int accent) {
        var row = Ui.row();
        row.padding(io.wispforest.owo.ui.core.Insets.of(4));
        row.surface(current ? Theme.framed(Theme.CARD, accent) : Theme.panel(Theme.CARD));
        row.child(done ? new IconView(Icon.CHECK, Theme.GOOD) : new Number(number, current ? accent : Theme.BORDER));
        var words = Ui.stretch();
        words.child(Txt.wrapped(done ? t("wl.step.done", text) : text, done ? Theme.MUTED : Theme.TEXT));
        row.child(words);
        return row;
    }

    private static final class Number extends BaseComponent {
        private final int number;
        private final int colour;

        Number(int number, int colour) {
            this.number = number;
            this.colour = colour;
            sizing(Sizing.fixed(Icon.SIZE), Sizing.fixed(Icon.SIZE));
        }

        @Override
        public void draw(OwoUIDrawContext context, int mouseX, int mouseY, float partialTicks, float delta) {
            Theme.framed(context, x, y, width, height, Theme.FIELD, colour);
            context.drawCenteredString(Minecraft.getInstance().font, String.valueOf(number), x + width / 2, y + 2,
                    Theme.TEXT);
        }
    }

    /** How many of the possible masts are stacked on a tower. */
    static final class MastMeter extends BaseComponent {
        private final int masts;
        private final int max;
        private final int accent;

        MastMeter(int masts, int max, int accent) {
            this.masts = masts;
            this.max = Math.max(1, max);
            this.accent = accent;
            sizing(Sizing.fill(100), Sizing.fixed(8));
        }

        @Override
        public void draw(OwoUIDrawContext context, int mouseX, int mouseY, float partialTicks, float delta) {
            int cells = Math.min(max, 32);
            for (int i = 0; i < cells; i++) {
                int from = x + i * width / cells, to = x + (i + 1) * width / cells;
                boolean on = i < Math.round((float) masts * cells / max);
                context.fill(from, y, Math.max(from + 1, to - 1), y + height, on ? accent : Theme.FIELD);
            }
        }
    }

    /** How hard a password is to guess: a rough judgement from its length and mix, updated while typing. */
    static final class Strength extends BaseComponent {
        private final Supplier<String> password;

        Strength(Supplier<String> password) {
            this.password = password;
            sizing(Sizing.fill(100), Sizing.fixed(10));
        }

        static int score(String value) {
            if (value.isEmpty()) return 0;
            int kinds = 0;
            if (value.chars().anyMatch(Character::isLowerCase)) kinds++;
            if (value.chars().anyMatch(Character::isUpperCase)) kinds++;
            if (value.chars().anyMatch(Character::isDigit)) kinds++;
            if (value.chars().anyMatch(c -> !Character.isLetterOrDigit(c))) kinds++;
            if (value.length() < 8 || value.chars().distinct().count() < 4) return 1;
            return value.length() >= 14 || value.length() >= 10 && kinds >= 3 ? 3 : 2;
        }

        @Override
        public void draw(OwoUIDrawContext context, int mouseX, int mouseY, float partialTicks, float delta) {
            int score = score(password.get());
            int colour = score == 3 ? Theme.GOOD : score == 2 ? Theme.WARN : Theme.BAD;
            int bar = width / 2;
            for (int i = 0; i < 3; i++) {
                context.fill(x + i * bar / 3, y + 3, x + (i + 1) * bar / 3 - 2, y + 7,
                        i < score ? colour : Theme.BORDER);
            }
            if (score > 0) {
                context.drawString(Minecraft.getInstance().font, t("wl.strength." + score), x + bar + 4, y + 1,
                        colour, false);
            }
        }
    }
}
