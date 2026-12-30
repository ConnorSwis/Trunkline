package dev.trunkline.mod.gui.phone;

/**
 * A click of the holder. {@code op} is "look" (the {@code trunkline:join} link with {@code code} on {@code page}),
 * "take" (the confirmation), "dismiss", "hurry" (the answer a page waits for has been given)
 * or "engine" (the search engine {@code text}).
 */
public record SetupAction(String op, String page, String code, String text) {
    public static SetupAction look(String page, String code) {
        return new SetupAction("look", page, code, "");
    }

    public static SetupAction take() {
        return new SetupAction("take", "", "", "");
    }

    public static SetupAction dismiss() {
        return new SetupAction("dismiss", "", "", "");
    }

    public static SetupAction hurry() {
        return new SetupAction("hurry", "", "", "");
    }

    public static SetupAction engine(String name) {
        return new SetupAction("engine", "", "", name);
    }

    /** Never the code. */
    @Override
    public String toString() {
        return "SetupAction[op=" + op + "]";
    }
}
