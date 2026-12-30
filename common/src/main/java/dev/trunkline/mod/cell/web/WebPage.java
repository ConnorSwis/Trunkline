package dev.trunkline.mod.cell.web;

import java.util.List;

/**
 * A page as plain data: what the phone's browser draws. Everything in it has been bounded and stripped of
 * control characters; links are absolute {@code http://} URLs; there are no scripts and no styles.
 * {@code status} is the HTTP status, or 0 for a page which could not be fetched, in which case {@code error}
 * holds a code such as {@code not_found timeout refused no_address rate_limited too_large invalid}.
 */
public record WebPage(String url, int status, String title, String error, List<Block> blocks, List<Form> forms,
        PageTools tools) {
    public WebPage(String url, int status, String title, String error, List<Block> blocks, List<Form> forms) {
        this(url, status, title, error, blocks, forms, null);
    }

    public enum Kind {
        HEADING, SUBHEADING, TEXT, ITEM, PREFORMATTED, TABLE, IMAGE, FIELD, RULE
    }

    /** A run of text; {@code link} is null or an absolute URL. */
    public record Span(String text, String link) {
    }

    /**
     * {@code spans} for text kinds, {@code rows} for TABLE, {@code picture} (may be null: show {@code spans},
     * the alternative text) for IMAGE, {@code form} and {@code field} (indexes) for FIELD.
     */
    public record Block(Kind kind, List<Span> spans, List<List<String>> rows, Picture picture, int form, int field) {
        public static Block text(Kind kind, List<Span> spans) {
            return new Block(kind, List.copyOf(spans), List.of(), null, -1, -1);
        }
    }

    public record Form(String action, boolean post, List<Field> fields) {
    }

    /**
     * {@code type}: text, password, hidden, checkbox, radio, textarea, select or submit, or one of {@link Senses},
     * whose {@code value} is "" until the holder asked the phone for it.
     */
    public record Field(String name, String type, String value, String label, List<Option> options, boolean checked) {
    }

    public record Option(String value, String label) {
    }

    /** A picture in computer colours: per row a text, foreground and background hex digit per cell. */
    public record Picture(int width, int height, List<String> text, List<String> fg, List<String> bg) {
    }

    public static WebPage error(String url, String code, String message) {
        return new WebPage(url, 0, "Page not loaded", code,
                List.of(Block.text(Kind.HEADING, List.of(new Span("This page did not load", null))),
                        Block.text(Kind.TEXT, List.of(new Span(message, null)))),
                List.of());
    }
}
