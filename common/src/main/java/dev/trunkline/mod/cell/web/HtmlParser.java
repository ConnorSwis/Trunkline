package dev.trunkline.mod.cell.web;

import dev.trunkline.mod.cell.web.WebPage.Block;
import dev.trunkline.mod.cell.web.WebPage.Field;
import dev.trunkline.mod.cell.web.WebPage.Form;
import dev.trunkline.mod.cell.web.WebPage.Kind;
import dev.trunkline.mod.cell.web.WebPage.Option;
import dev.trunkline.mod.cell.web.WebPage.Span;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * Turns untrusted HTML into the bounded page model. It never fails: what it does not understand is ignored,
 * and what exceeds a limit is left out. Scripts and styles are dropped.
 */
public final class HtmlParser {
    public static final int MAX_BLOCKS = 400;
    public static final int MAX_TEXT = 16_000;
    public static final int MAX_FORMS = 8;
    public static final int MAX_FIELDS = 64;
    public static final int MAX_OPTIONS = 64;
    public static final int MAX_ROWS = 40;
    public static final int MAX_COLUMNS = 8;
    public static final int MAX_IMAGES = 4;
    private static final int MAX_VALUE = 1024;

    /** An image the page names: the block to fill in once it has been fetched. */
    /** {@code <meta http-equiv="refresh">}: load {@code url} after so many seconds. */
    public record Refresh(int seconds, WebUrl url) {
    }

    /** A page never reloads itself more often than this. */
    public static final int MIN_REFRESH = 5;
    public static final int MAX_REFRESH = 3600;
    private static final java.util.regex.Pattern REFRESH = java.util.regex.Pattern.compile(
            "\\s*(\\d{1,9})\\s*(?:[;,]\\s*url\\s*=\\s*[\"']?([^\"']*).*)?",
            java.util.regex.Pattern.CASE_INSENSITIVE | java.util.regex.Pattern.DOTALL);

    public record ImageRef(int block, WebUrl url) {
    }

    /** {@code refused}: the page would let what the phone fills in leave it, and is not shown at all. */
    public record Parsed(String title, List<Block> blocks, List<Form> forms, List<ImageRef> images, Refresh refresh,
            PageTools tools, boolean refused) {
        public Parsed(String title, List<Block> blocks, List<Form> forms, List<ImageRef> images, Refresh refresh) {
            this(title, blocks, forms, images, refresh, null, false);
        }
    }

    private static final int MAX_SCREENS = 24;
    private static final int MAX_LISTS = 8;
    /** Attributes which lead somewhere: a placeholder in one is allowed only in a phone action. */
    private static final List<String> ADDRESSES = List.of("href", "src", "action", "formaction", "data", "poster",
            "background", "ping");

    private static final class FormBuilder {
        String action;
        boolean post;
        /** The screen it was written in, or -1 outside every screen. */
        int screen = -1;
        final List<Field> fields = new ArrayList<>();
    }

    private final WebUrl base;
    private final List<Block> blocks = new ArrayList<>();
    private final List<FormBuilder> forms = new ArrayList<>();
    private final List<ImageRef> images = new ArrayList<>();
    private final List<Span> spans = new ArrayList<>();
    private final StringBuilder run = new StringBuilder();
    private final StringBuilder title = new StringBuilder();
    private Kind kind = Kind.TEXT;
    private String link;
    private int textUsed;
    private boolean pre;
    private boolean inTitle;
    private FormBuilder form;
    private List<List<String>> table;
    private List<String> row;
    private StringBuilder cell;
    /** Where links lie in the cell: start, end and target. */
    private final List<Object[]> cellLinks = new ArrayList<>();
    /** The cells of the row and of the table as runs, for those which hold links. */
    private List<List<Span>> rowRuns;
    private final List<List<List<Span>>> tableRuns = new ArrayList<>();
    /** Tables inside the table: their rows join the outer one. */
    private int nested;
    // select, option, textarea and button collect their content
    private Map<String, String> select;
    private final List<Option> options = new ArrayList<>();
    private String selected;
    private Map<String, String> option;
    private Map<String, String> textarea;
    private Map<String, String> button;
    private Refresh refresh;
    private final StringBuilder collected = new StringBuilder();
    private final List<PageTools.Screen> screens = new ArrayList<>();
    private final List<PageTools.Repeat> lists = new ArrayList<>();
    /** The screens which hold a list, -1 for outside every screen. */
    private final java.util.Set<Integer> listed = new java.util.HashSet<>();
    private String screen;
    private int screenFrom;
    private int sections;
    private Map<String, String> repeat;
    private int repeatFrom;
    private boolean unsafe;

    private HtmlParser(WebUrl base) {
        this.base = base;
    }

    private static final java.util.regex.Pattern JOIN_LINK =
            java.util.regex.Pattern.compile("trunkline:join\\?code=([A-Za-z0-9]{12})");

    private static final java.util.regex.Pattern NOTICE_LINK =
            java.util.regex.Pattern.compile("trunkline:notify\\?code=([A-Za-z0-9]{8})");

    /**
     * The links which stay in the phone: {@link PhoneLink} on any page, those to install an app or to confirm only
     * on a secure page, and so {@code trunkline:join?code=...} and {@code trunkline:notify?code=...}.
     */
    private String phoneLink(String href) {
        // What the phone itself fills in or does: kept as written, filled in when it is handed out.
        if (PhoneTools.isAction(href) && (PhoneTools.holds(href) || href.strip().startsWith("trunkline:")
                && !href.strip().startsWith("trunkline:contact"))) {
            return href.strip();
        }
        var link = PhoneLink.parse(href);
        if (link != null) return !link.secureOnly() || base.secure() ? href.strip() : null;
        if (href == null || !base.secure()) return null;
        var notice = NOTICE_LINK.matcher(href.strip());
        if (notice.matches()) return "trunkline:notify?code=" + notice.group(1).toUpperCase(java.util.Locale.ROOT);
        var join = JOIN_LINK.matcher(href.strip());
        return join.matches() ? "trunkline:join?code=" + join.group(1).toUpperCase(java.util.Locale.ROOT) : null;
    }

    public static Parsed parse(String html, WebUrl base) {
        var parser = new HtmlParser(base);
        parser.run(html);
        return parser.result();
    }

    private Parsed result() {
        endRepeat();
        endScreen();
        endCollected();
        endTable();
        flush(Kind.TEXT);
        var out = new ArrayList<Form>();
        for (var builder : forms) out.add(new Form(builder.action, builder.post, List.copyOf(builder.fields)));
        var tools = screens.isEmpty() && lists.isEmpty() ? null
                : new PageTools(List.copyOf(screens), List.copyOf(lists));
        boolean refused = tools != null && (unsafe || leaks(out));
        var shown = tools == null || screens.isEmpty() ? anchors(blocks) : List.copyOf(blocks);
        return new Parsed(clean(title.toString(), 100), shown, List.copyOf(out), List.copyOf(images), refresh,
                tools, refused);
    }

    /** Without screens a link to "#..." is a link to the page itself, as it always was. */
    private List<Block> anchors(List<Block> all) {
        return all.stream().map(b -> b.spans().stream().noneMatch(s -> s.link() != null && s.link().startsWith("#"))
                ? b : new Block(b.kind(), b.spans().stream()
                        .map(s -> s.link() != null && s.link().startsWith("#") ? new Span(s.text(), base.toString())
                                : s).toList(), b.rows(), b.picture(), b.form(), b.field())).toList();
    }

    /**
     * Whether a form which goes to a site could carry what the phone filled in: it holds a placeholder, or it is on a
     * screen with a phone list (what is outside every screen is on all of them).
     */
    private boolean leaks(List<Form> made) {
        for (int i = 0; i < made.size(); i++) {
            var form = made.get(i);
            if (PhoneTools.isAction(form.action())) continue;
            int on = forms.get(i).screen;
            if (listed.contains(-1) || listed.contains(on) || on < 0 && !listed.isEmpty()) return true;
            for (var field : form.fields()) {
                if (PhoneTools.holds(field.name()) || PhoneTools.holds(field.value())
                        || field.options().stream().anyMatch(o -> PhoneTools.holds(o.value())
                                || PhoneTools.holds(o.label()))) {
                    return true;
                }
            }
        }
        return false;
    }

    /** A screen or a list begins or ends: nothing which was open reaches across. */
    private void boundary() {
        endCollected();
        endTable();
        flush(Kind.TEXT);
        link = null;
        form = null;
    }

    private void startScreen(Map<String, String> attr) {
        var id = clean(attr.getOrDefault("id", ""), 32);
        if (screen != null) {
            sections++;
        } else if (!id.isEmpty() && repeat == null && screens.size() < MAX_SCREENS) {
            boundary();
            screen = id;
            screenFrom = blocks.size();
            sections = 0;
        }
    }

    private void endScreen() {
        if (screen == null) return;
        endRepeat();
        boundary();
        screens.add(new PageTools.Screen(screen, screenFrom, blocks.size()));
        screen = null;
    }

    private void startRepeat(Map<String, String> attr) {
        if (repeat != null || lists.size() >= MAX_LISTS) {
            unsafe = true;
            return;
        }
        boundary();
        repeat = attr;
        repeatFrom = blocks.size();
        listed.add(screen == null ? -1 : screens.size());
    }

    private void endRepeat() {
        if (repeat == null) return;
        boundary();
        lists.add(new PageTools.Repeat(clean(repeat.getOrDefault("of", ""), 16).toLowerCase(Locale.ROOT),
                clean(repeat.getOrDefault("peer", ""), 160), clean(repeat.getOrDefault("key", ""), 64),
                clean(repeat.getOrDefault("page", ""), 16), repeatFrom, blocks.size()));
        repeat = null;
    }

    private void check(String name, Map<String, String> attr) {
        for (var key : ADDRESSES) {
            var value = attr.get(key);
            if (value == null || !PhoneTools.holds(value)) continue;
            var target = value.strip();
            boolean fine = name.equals("a") && key.equals("href") && (target.startsWith("#")
                    || PhoneTools.isAction(target))
                    || name.equals("form") && key.equals("action") && PhoneTools.isAction(target);
            if (!fine) unsafe = true;
        }
        if (name.equals("meta") && PhoneTools.holds(attr.get("content"))) unsafe = true;
    }

    private void meta(Map<String, String> attr) {
        if (refresh != null || !"refresh".equalsIgnoreCase(attr.get("http-equiv"))) return;
        var match = REFRESH.matcher(attr.getOrDefault("content", ""));
        if (!match.matches() || match.group(2) != null && PhoneLink.phoneScheme(match.group(2))) return;
        int seconds = Math.max(MIN_REFRESH, Math.min(MAX_REFRESH, Integer.parseInt(match.group(1))));
        var target = match.group(2) == null || match.group(2).isBlank() ? base : base.resolve(match.group(2).strip());
        // A secure page never sends anybody to an open one.
        if (target != null && (target.secure() || !base.secure())) refresh = new Refresh(seconds, target);
    }

    private void run(String html) {
        int at = 0, length = html.length();
        while (at < length) {
            int open = html.indexOf('<', at);
            if (open < 0) open = length;
            if (open > at) text(entities(html.substring(at, open)));
            if (open >= length) break;
            if (html.startsWith("<!--", open)) {
                int end = html.indexOf("-->", open + 4);
                at = end < 0 ? length : end + 3;
                continue;
            }
            char next = open + 1 < length ? html.charAt(open + 1) : 0;
            if (!(Character.isLetter(next) || next == '/' || next == '!')) {
                text("<");
                at = open + 1;
                continue;
            }
            // The end of the tag, ignoring '>' inside quotes.
            int end = open + 1;
            char quote = 0;
            while (end < length && (quote != 0 || html.charAt(end) != '>')) {
                char c = html.charAt(end);
                if (quote != 0) {
                    if (c == quote) quote = 0;
                } else if ((c == '"' || c == '\'') && html.charAt(end - 1) == '=') {
                    quote = c;
                }
                end++;
            }
            var inside = html.substring(open + 1, end);
            at = end + 1;
            boolean closing = inside.startsWith("/");
            int i = closing ? 1 : 0;
            int start = i;
            while (i < inside.length() && (Character.isLetterOrDigit(inside.charAt(i)) || inside.charAt(i) == '-')) i++;
            var name = inside.substring(start, i).toLowerCase(Locale.ROOT);
            if (name.equals("script") || name.equals("style")) {
                if (!closing) {
                    int skip = indexOfIgnoreCase(html, "</" + name, at);
                    at = skip < 0 ? length : skip;
                }
                continue;
            }
            if (closing) close(name);
            else open(name, attributes(inside.substring(i)));
        }
    }

    private static int indexOfIgnoreCase(String text, String wanted, int from) {
        for (int i = from; i + wanted.length() <= text.length(); i++) {
            if (text.regionMatches(true, i, wanted, 0, wanted.length())) return i;
        }
        return -1;
    }

    private static Map<String, String> attributes(String text) {
        var out = new LinkedHashMap<String, String>();
        int i = 0, n = text.length();
        while (i < n && out.size() < 32) {
            while (i < n && (Character.isWhitespace(text.charAt(i)) || text.charAt(i) == '/')) i++;
            int start = i;
            while (i < n && !Character.isWhitespace(text.charAt(i)) && text.charAt(i) != '=' && text.charAt(i) != '/') i++;
            var name = text.substring(start, i).toLowerCase(Locale.ROOT);
            while (i < n && Character.isWhitespace(text.charAt(i))) i++;
            var value = "";
            if (i < n && text.charAt(i) == '=') {
                i++;
                while (i < n && Character.isWhitespace(text.charAt(i))) i++;
                if (i < n && (text.charAt(i) == '"' || text.charAt(i) == '\'')) {
                    char quote = text.charAt(i++);
                    int from = i;
                    while (i < n && text.charAt(i) != quote) i++;
                    value = text.substring(from, i);
                    i++;
                } else {
                    int from = i;
                    while (i < n && !Character.isWhitespace(text.charAt(i))) i++;
                    value = text.substring(from, i);
                }
            }
            if (!name.isEmpty()) out.putIfAbsent(name, entities(value));
            else if (i == start) i++;
        }
        return out;
    }

    static String entities(String text) {
        if (text.indexOf('&') < 0) return text;
        var out = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            int end = -1;
            // Only a near ';' counts; searching the whole text for each '&' would be quadratic.
            for (int j = i + 1; c == '&' && end < 0 && j <= i + 10 && j < text.length(); j++) {
                if (text.charAt(j) == ';') end = j;
            }
            if (end < 0) {
                out.append(c);
                continue;
            }
            var name = text.substring(i + 1, end);
            String value = switch (name) {
                case "amp" -> "&";
                case "lt" -> "<";
                case "gt" -> ">";
                case "quot" -> "\"";
                case "apos" -> "'";
                case "nbsp" -> " ";
                default -> {
                    if (name.matches("#[0-9]{1,7}|#[xX][0-9a-fA-F]{1,6}")) {
                        boolean hex = name.charAt(1) == 'x' || name.charAt(1) == 'X';
                        int code = Integer.parseInt(name.substring(hex ? 2 : 1), hex ? 16 : 10);
                        yield Character.isValidCodePoint(code) ? Character.toString(code) : "";
                    }
                    yield null;
                }
            };
            if (value == null) {
                out.append(c);
            } else {
                out.append(value);
                i = end;
            }
        }
        return out.toString();
    }

    /** One line without control characters, at most {@code max} characters. */
    static String clean(String text, int max) {
        var out = new StringBuilder();
        boolean space = false;
        for (int i = 0; i < text.length() && out.length() < max; i++) {
            char c = text.charAt(i);
            if (Character.isWhitespace(c) || Character.isISOControl(c)) {
                space = out.length() > 0;
                continue;
            }
            if (space) out.append(' ');
            space = false;
            out.append(c);
        }
        return out.toString();
    }

    private void text(String text) {
        if (inTitle) {
            if (title.length() < 200) title.append(text);
        } else if (select != null || textarea != null || button != null) {
            if (collected.length() < MAX_VALUE) collected.append(text);
        } else if (cell != null) {
            if (cell.length() < 200) {
                int from = cell.length();
                cell.append(text);
                if (link != null) cellLinks.add(new Object[] { from, cell.length(), link });
            }
        } else if (table == null) {
            append(text);
        }
    }

    private void append(String text) {
        for (int i = 0; i < text.length() && textUsed < MAX_TEXT; i++) {
            char c = text.charAt(i);
            if (pre && c == '\n') {
                run.append(c);
            } else if (Character.isWhitespace(c) || Character.isISOControl(c)) {
                if (pre) run.append(' ');
                else if (!endsInSpace()) run.append(' ');
                else continue;
            } else {
                run.append(c);
            }
            textUsed++;
        }
    }

    private boolean endsInSpace() {
        if (run.length() > 0) return run.charAt(run.length() - 1) == ' ';
        return spans.isEmpty() || spans.getLast().text().endsWith(" ");
    }

    private void endSpan() {
        if (run.length() > 0) {
            spans.add(new Span(run.toString(), link));
            run.setLength(0);
        }
    }

    private void flush(Kind next) {
        endSpan();
        if (spans.stream().anyMatch(s -> !s.text().isBlank())) add(Block.text(kind, spans));
        spans.clear();
        kind = next;
    }

    private boolean add(Block block) {
        if (blocks.size() >= MAX_BLOCKS) return false;
        blocks.add(block);
        return true;
    }

    private void open(String name, Map<String, String> attr) {
        if (select != null && !name.equals("option")) {
            if (!name.equals("optgroup")) endCollected();
        }
        check(name, attr);
        if (name.equals("section")) startScreen(attr);
        if (name.equals("phone-list")) startRepeat(attr);
        switch (name) {
            case "title" -> inTitle = true;
            case "meta" -> meta(attr);
            case "h1" -> flush(Kind.HEADING);
            case "h2", "h3", "h4", "h5", "h6" -> flush(Kind.SUBHEADING);
            case "li" -> flush(Kind.ITEM);
            case "p", "div", "ul", "ol", "blockquote", "center", "header", "footer", "nav", "section" -> flush(Kind.TEXT);
            case "br" -> {
                if (cell != null) cell.append(' ');
                else flush(kind);
            }
            case "hr" -> {
                flush(Kind.TEXT);
                add(new Block(Kind.RULE, List.of(), List.of(), null, -1, -1));
            }
            case "pre" -> {
                flush(Kind.PREFORMATTED);
                pre = true;
            }
            case "a" -> {
                endSpan();
                var href = attr.get("href");
                boolean anchor = href != null && href.strip().startsWith("#");
                var target = anchor || PhoneLink.phoneScheme(href) ? null : base.resolve(href);
                link = attr.containsKey("href") && target != null ? target.toString() : null;
                if (anchor) link = href.strip().length() <= 512 ? href.strip() : null;
                if (link == null) link = phoneLink(href);
            }
            case "img" -> image(attr);
            case "table" -> {
                if (table == null) {
                    flush(Kind.TEXT);
                    table = new ArrayList<>();
                } else {
                    // The cell which only holds the inner table is no cell of its own.
                    if (cell != null && cell.toString().isBlank()) cell = null;
                    endRow();
                    nested++;
                }
            }
            case "tr" -> {
                if (table != null) {
                    endRow();
                    row = new ArrayList<>();
                    rowRuns = new ArrayList<>();
                }
            }
            case "td", "th" -> {
                if (table != null) {
                    endCell();
                    if (row == null) {
                        row = new ArrayList<>();
                        rowRuns = new ArrayList<>();
                    }
                    cell = new StringBuilder();
                    cellLinks.clear();
                }
            }
            case "form" -> {
                flush(Kind.TEXT);
                form = null;
                var given = attr.getOrDefault("action", "");
                // A phone action is one of the phone's tools or nothing: it never becomes an address.
                var action = PhoneLink.phoneScheme(given)
                        ? PhoneTools.isAction(given) ? given.strip() : null
                        : Objects.toString(base.resolve(given), null);
                if (action != null && forms.size() < MAX_FORMS) {
                    form = new FormBuilder();
                    form.screen = screen == null ? -1 : screens.size();
                    form.action = action;
                    form.post = "post".equalsIgnoreCase(attr.get("method"));
                    forms.add(form);
                }
            }
            case "input" -> input(attr);
            case "select" -> {
                select = attr;
                options.clear();
                selected = null;
                collected.setLength(0);
            }
            case "option" -> {
                endOption();
                option = attr;
                collected.setLength(0);
            }
            case "textarea" -> {
                textarea = attr;
                collected.setLength(0);
            }
            case "button" -> {
                button = attr;
                collected.setLength(0);
            }
            default -> {
            }
        }
    }

    private void close(String name) {
        switch (name) {
            case "title" -> inTitle = false;
            case "h1", "h2", "h3", "h4", "h5", "h6", "li", "p", "div", "ul", "ol", "blockquote" -> flush(Kind.TEXT);
            case "pre" -> {
                flush(Kind.TEXT);
                pre = false;
            }
            case "a" -> {
                endSpan();
                link = null;
            }
            case "td", "th" -> endCell();
            case "tr" -> endRow();
            case "table" -> {
                if (nested > 0) {
                    endRow();
                    nested--;
                } else {
                    endTable();
                }
            }
            case "form" -> {
                flush(Kind.TEXT);
                form = null;
            }
            case "option" -> endOption();
            case "select", "textarea", "button" -> endCollected();
            case "phone-list" -> endRepeat();
            case "section" -> {
                if (screen != null && sections-- <= 0) endScreen();
                else flush(Kind.TEXT);
            }
            default -> {
            }
        }
    }

    private void endCell() {
        if (cell == null) return;
        if (row != null && row.size() < MAX_COLUMNS) {
            var value = clean(cell.toString(), 80);
            textUsed += value.length();
            row.add(textUsed > MAX_TEXT ? "" : value);
            rowRuns.add(textUsed > MAX_TEXT ? List.of() : cellRuns());
        }
        cell = null;
    }

    /** The cell as text and links, in order. */
    private List<Span> cellRuns() {
        var out = new ArrayList<Span>();
        var text = cell.toString();
        int at = 0;
        for (var mark : cellLinks) {
            int from = (int) mark[0];
            int to = Math.min(text.length(), (int) mark[1]);
            if (from >= text.length()) break;
            run(out, text.substring(at, from), null);
            run(out, text.substring(from, to), (String) mark[2]);
            at = to;
        }
        run(out, text.substring(at), null);
        return out;
    }

    private static void run(List<Span> out, String raw, String target) {
        var text = clean(raw, 80);
        if (!text.isEmpty()) out.add(new Span(out.isEmpty() ? text : " " + text, target));
    }

    private void endRow() {
        endCell();
        if (row != null && !row.isEmpty() && table != null && table.size() < MAX_ROWS) {
            table.add(List.copyOf(row));
            tableRuns.add(rowRuns);
        }
        row = null;
    }

    private void endTable() {
        endRow();
        if (table != null && !table.isEmpty()) {
            add(new Block(Kind.TABLE, linkedRows(), List.copyOf(table), null, -1, -1));
        }
        table = null;
        tableRuns.clear();
    }

    /** Of a table with links: every row as runs, each row ended by a run "\n". Without links nothing is added. */
    private List<Span> linkedRows() {
        if (tableRuns.stream().flatMap(List::stream).flatMap(List::stream).noneMatch(s -> s.link() != null)) {
            return List.of();
        }
        var out = new ArrayList<Span>();
        for (var cells : tableRuns) {
            for (int i = 0; i < Math.min(16, cells.size()); i++) {
                if (i > 0) out.add(new Span("  |  ", null));
                out.addAll(cells.get(i));
            }
            out.add(new Span("\n", null));
        }
        return List.copyOf(out);
    }

    private void image(Map<String, String> attr) {
        flush(kind);
        var alt = clean(attr.getOrDefault("alt", "picture"), 80);
        if (blocks.size() >= MAX_BLOCKS) return;
        var url = base.resolve(attr.get("src"));
        // A list's picture would be repeated in every row; it keeps its alternative text.
        if (url != null && attr.containsKey("src") && images.size() < MAX_IMAGES && repeat == null) {
            images.add(new ImageRef(blocks.size(), url));
        }
        add(new Block(Kind.IMAGE, List.of(new Span(alt, link)), List.of(), null, -1, -1));
    }

    private void field(String name, String type, String value, String label, List<Option> choices, boolean checked) {
        if (form == null || forms.stream().mapToInt(f -> f.fields.size()).sum() >= MAX_FIELDS) return;
        flush(kind);
        if (!type.equals("hidden")) {
            if (!add(new Block(Kind.FIELD, List.of(), List.of(), null, forms.indexOf(form), form.fields.size()))) return;
        }
        form.fields.add(new Field(name, type, value, label, List.copyOf(choices), checked));
    }

    private static String value(String text) {
        return text.length() > MAX_VALUE ? text.substring(0, MAX_VALUE) : text;
    }

    private void input(Map<String, String> attr) {
        var type = attr.getOrDefault("type", "text").toLowerCase(Locale.ROOT);
        type = switch (type) {
            case "password", "hidden", "checkbox", "radio", "submit" -> type;
            case Senses.LOCATION, Senses.SIGNAL, Senses.ITEM -> type;
            case "button", "reset", "file", "image" -> null;
            default -> "text";
        };
        if (type == null) return;
        var name = clean(attr.getOrDefault("name", ""), 64);
        if (Senses.is(type) && form != null && PhoneTools.isAction(form.action)) return;
        if (Senses.is(type)) {
            // A page asks and never fills one in itself.
            field(name, type, "", clean(attr.getOrDefault("placeholder", name), 40), List.of(), false);
            return;
        }
        var standard = type.equals("checkbox") || type.equals("radio") ? "on" : type.equals("submit") ? "Submit" : "";
        var given = value(attr.getOrDefault("value", standard));
        var label = type.equals("submit") ? clean(given, 40) : clean(attr.getOrDefault("placeholder", name), 40);
        field(name, type, given, label, List.of(), attr.containsKey("checked"));
    }

    private void endOption() {
        if (option == null) return;
        var label = clean(collected.toString(), 80);
        var value = value(option.getOrDefault("value", label));
        if (options.size() < MAX_OPTIONS) {
            options.add(new Option(value, label));
            if (option.containsKey("selected")) selected = value;
        }
        option = null;
        collected.setLength(0);
    }

    private void endCollected() {
        if (select != null) {
            endOption();
            var name = clean(select.getOrDefault("name", ""), 64);
            var chosen = selected != null ? selected : options.isEmpty() ? "" : options.getFirst().value();
            select = null;
            field(name, "select", chosen, name, options, false);
        } else if (textarea != null) {
            var name = clean(textarea.getOrDefault("name", ""), 64);
            textarea = null;
            field(name, "textarea", value(collected.toString().replace("\r", "")), name, List.of(), false);
        } else if (button != null) {
            var type = button.getOrDefault("type", "submit");
            var label = clean(collected.toString(), 40);
            var name = clean(button.getOrDefault("name", ""), 64);
            var given = value(button.getOrDefault("value", label));
            button = null;
            if (type.equalsIgnoreCase("submit")) {
                field(name, "submit", given, label.isEmpty() ? "Submit" : label, List.of(), false);
            }
        }
        collected.setLength(0);
    }
}
