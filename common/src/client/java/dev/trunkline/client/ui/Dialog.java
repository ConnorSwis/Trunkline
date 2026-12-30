package dev.trunkline.client.ui;

import io.wispforest.owo.ui.container.FlowLayout;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;
import net.minecraft.network.chat.Component;

/**
 * An edit or confirmation dialog. The form's values live in the builder's own model, so the body can be rebuilt
 * at any time (another choice, a resized window) without losing what was typed. Save is disabled while a field
 * is invalid; closing with changes asks first.
 */
public final class Dialog {
    final Component title;
    /** Fills the body; called again after {@link #rebuild()}. */
    final Consumer<Dialog> body;
    final Component confirm;
    final Runnable save;
    boolean danger;
    private Supplier<Object> model = () -> "";
    private Object initial = "";
    FlowLayout content;
    final List<Check> checks = new ArrayList<>();
    Btn saveButton;
    Txt errorText;
    Component error;
    /** The configuration revision the dialog was opened on; kept by the screen. */
    public int revision;
    /** The dialog edits an entry by its position in a list, so it cannot be saved against a newer list. */
    public boolean byIndex;
    Runnable rebuild = () -> {
    };

    private record Check(TextInput input, Txt reason, Supplier<Component> problem) {
    }

    public Dialog(Component title, Component confirm, Consumer<Dialog> body, Runnable save) {
        this.title = title;
        this.confirm = confirm;
        this.body = body;
        this.save = save;
    }

    /** What the player has chosen, to tell whether anything was changed. */
    public Dialog model(Supplier<Object> model) {
        this.model = model;
        this.initial = model.get();
        return this;
    }

    public Dialog danger() {
        this.danger = true;
        return this;
    }

    public boolean dirty() {
        return !java.util.Objects.equals(initial, model.get());
    }

    public FlowLayout content() {
        return content;
    }

    public void add(io.wispforest.owo.ui.core.Component child) {
        content.child(child);
    }

    /** A label (with a tooltip giving an example) above a control. */
    public void field(Component label, Component tooltip, io.wispforest.owo.ui.core.Component control) {
        var column = Ui.column();
        column.gap(2);
        var name = Txt.line(label, Theme.MUTED);
        if (tooltip != null) {
            name.tooltip(tooltip);
            control.tooltip(tooltip);
        }
        column.child(name);
        column.child(control);
        content.child(column);
    }

    /**
     * A typed field: {@code problem} gives the reason the value cannot be used, or null. The reason shows beside
     * the field as the player types and keeps Save disabled.
     */
    public TextInput text(String id, Component label, Component tooltip, String value, int maxLength,
            Consumer<String> changed, Supplier<Component> problem) {
        var reason = Txt.wrapped(Component.empty(), Theme.BAD);
        var input = new TextInput("field-" + id, value, maxLength, null, next -> {
            changed.accept(next);
            validate();
        });
        if (tooltip != null) input.box().setTooltip(net.minecraft.client.gui.components.Tooltip.create(tooltip));
        var column = Ui.column();
        column.gap(2);
        var name = Txt.line(label, Theme.MUTED);
        if (tooltip != null) name.tooltip(tooltip);
        column.child(name);
        column.child(input.component());
        content.child(column);
        checks.add(new Check(input, reason, problem));
        var first = problem.get();
        if (first != null) {
            reason.text(first);
            column.child(reason);
            input.invalid(true);
        }
        return input;
    }

    /**
     * Something which must be chosen with a control before Save: {@code problem} says what is missing, or null.
     * The body is rebuilt by such controls, so the answer is taken as it is built.
     */
    public void require(Supplier<Component> problem) {
        var reason = Txt.wrapped(Component.empty(), Theme.WARN);
        var first = problem.get();
        if (first != null) {
            reason.text(first);
            content.child(reason);
        }
        checks.add(new Check(null, reason, problem));
    }

    /** Checks every field again. */
    public void validate() {
        boolean valid = true;
        for (var check : checks) {
            var problem = check.problem.get();
            valid &= problem == null;
            if (check.input == null) continue;
            check.input.invalid(problem != null);
            var column = (FlowLayout) check.input.component().parent();
            if (column == null) continue;
            boolean shown = column.children().contains(check.reason);
            if (problem == null) {
                if (shown) column.removeChild(check.reason);
            } else {
                check.reason.text(problem);
                if (!shown) column.child(check.reason);
            }
        }
        if (saveButton != null) saveButton.enabled(valid);
    }

    public boolean valid() {
        return checks.stream().allMatch(c -> c.problem.get() == null);
    }

    /** Builds the body again, for a choice which changes which fields there are. */
    public void rebuild() {
        rebuild.run();
    }

    /** What the server said was wrong; shown above the buttons until the next change. */
    public void error(Component error) {
        this.error = error;
        rebuild();
    }
}
