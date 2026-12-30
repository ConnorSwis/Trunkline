package dev.trunkline.client.phone;

import dev.trunkline.client.ui.Theme;
import dev.trunkline.client.ui.Widget;
import dev.trunkline.mod.cell.approve.ApprovalPin;
import io.wispforest.owo.ui.core.OwoUIDrawContext;
import io.wispforest.owo.ui.core.Sizing;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.IntSupplier;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import net.minecraft.network.chat.Component;

/**
 * A PIN typed as on a phone: dots which fill, one line under them, and the keys 1 to 9, 0 and delete. It keeps
 * nothing itself: the digits live where {@code value} and {@code set} say, are drawn only as dots, and are never
 * part of a tooltip or a log. The keyboard reaches it through {@link #type}, {@link #erase} and {@link #enter}.
 */
final class PinPad extends Widget {
    private static final String KEYS = "123456789 0<";
    private static final int GAP = 2;
    private static final int HEAD = 21;
    private static final long PRESSED = 140;
    private static final long SHAKE = 400;

    private final Supplier<String> value;
    private final Consumer<String> set;
    private final Runnable enter;
    private final BooleanSupplier locked;
    private final Supplier<Component> line;
    private final IntSupplier colour;
    private final LongSupplier shakenAt;
    private final int key;
    private char last;
    private long lastAt;

    PinPad(int keyHeight, Supplier<String> value, Consumer<String> set, Runnable enter, BooleanSupplier locked,
            Supplier<Component> line, IntSupplier colour, LongSupplier shakenAt) {
        this.key = keyHeight;
        this.value = value;
        this.set = set;
        this.enter = enter;
        this.locked = locked;
        this.line = line;
        this.colour = colour;
        this.shakenAt = shakenAt;
        sizing(Sizing.fill(100), Sizing.fixed(HEAD + 4 * keyHeight + 3 * GAP));
    }

    /** What the line under the dots says. */
    Component said() {
        return line.get();
    }

    /** A digit from the keyboard or a key. */
    void type(char digit) {
        if (locked.getAsBoolean() || digit < '0' || digit > '9') return;
        pressed(digit);
        var now = value.get();
        if (now.length() < ApprovalPin.MAX_DIGITS) set.accept(now + digit);
    }

    void erase() {
        if (locked.getAsBoolean()) return;
        pressed('<');
        var now = value.get();
        if (!now.isEmpty()) set.accept(now.substring(0, now.length() - 1));
    }

    void enter() {
        if (!locked.getAsBoolean()) enter.run();
    }

    private void pressed(char which) {
        last = which;
        lastAt = System.currentTimeMillis();
    }

    private int keyWidth() {
        return Math.min(Math.max(24, key * 5 / 2), (width - 2 * GAP) / 3);
    }

    private int left() {
        return x + (width - 3 * keyWidth() - 2 * GAP) / 2;
    }

    @Override
    public boolean canFocus(FocusSource source) {
        return false;
    }

    @Override
    public boolean onMouseDown(double mouseX, double mouseY, int button) {
        if (button != 0) return true;
        double across = x + mouseX - left(), down = mouseY - HEAD;
        int column = (int) Math.floor(across / (keyWidth() + GAP)), row = (int) Math.floor(down / (key + GAP));
        if (column < 0 || column > 2 || row < 0 || row > 3) return true;
        char which = KEYS.charAt(row * 3 + column);
        if (which == ' ' || locked.getAsBoolean()) return true;
        Theme.click();
        if (which == '<') erase();
        else type(which);
        return true;
    }

    @Override
    protected void press(double atX, double atY) {
    }

    @Override
    public void draw(OwoUIDrawContext context, int mouseX, int mouseY, float partialTicks, float delta) {
        long now = System.currentTimeMillis();
        long since = now - shakenAt.getAsLong();
        int shake = since < SHAKE ? (int) Math.round(Math.sin(since / 22.0) * 4 * (SHAKE - since) / SHAKE) : 0;
        int typed = value.get().length();
        int dots = Math.max(ApprovalPin.MIN_DIGITS, typed);
        int at = x + (width - (dots * 10 - 4)) / 2 + shake;
        for (int i = 0; i < dots; i++) {
            int ring = since < SHAKE ? Theme.BAD : Theme.MUTED;
            Theme.rounded(context, at + i * 10, y + 1, 6, 6, i < typed ? Theme.TEXT : ring);
            if (i >= typed) Theme.rounded(context, at + i * 10 + 1, y + 2, 4, 4, 0xFF11151D);
        }
        var font = Parts.font();
        var words = line.get();
        int wide = Math.min(width, font.width(words));
        Parts.text(context, words, x + (width - wide) / 2, y + 10, width, colour.getAsInt());

        boolean off = locked.getAsBoolean();
        int w = keyWidth(), from = left();
        for (int i = 0; i < KEYS.length(); i++) {
            char which = KEYS.charAt(i);
            if (which == ' ') continue;
            int kx = from + i % 3 * (w + GAP), ky = y + HEAD + i / 3 * (key + GAP);
            boolean down = which == last && now - lastAt < PRESSED;
            boolean over = !off && mouseX >= kx && mouseX < kx + w && mouseY >= ky && mouseY < ky + key;
            int face = off ? 0xFF1C2330 : down ? PhoneShell.ACCENT : over ? 0xFF46536B : 0xFF2A3344;
            int in = down ? 1 : 0;
            Theme.rounded(context, kx + in, ky + in, w - 2 * in, key - 2 * in, face);
            int ink = off ? 0xFF5B667C : Theme.TEXT;
            if (which == '<') {
                PixelIcons.ERASE.draw(context, kx + (w - 11) / 2, ky + (key - 11) / 2, ink);
            } else {
                var digit = String.valueOf(which);
                context.drawString(font, digit, kx + (w - font.width(digit) + 1) / 2, ky + (key - 7) / 2, ink,
                        false);
            }
        }
    }
}
