package dev.trunkline.mod.cell.web;

import dev.trunkline.mod.cell.web.WebPage.Block;
import dev.trunkline.mod.cell.web.WebPage.Field;
import dev.trunkline.mod.cell.web.WebPage.Form;
import dev.trunkline.mod.cell.web.WebPage.Kind;
import dev.trunkline.mod.cell.web.WebPage.Option;
import dev.trunkline.mod.cell.web.WebPage.Span;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Fills the screens and phone lists of a page in, on the server, for the phone's own holder. The result is only ever
 * drawn: filled text stays text, and it goes nowhere but into phone actions (the parser refused everything else).
 */
public final class PhoneFill {
    public static final int ROWS = 50;
    private static final int MAX_BLOCKS = 600;
    private static final int MAX_VALUE = 1024;

    /** The phone's data, read once for a page. Rows newest first, each a map of the names a placeholder uses. */
    public interface Source {
        List<Map<String, String>> rows(String of, String peer, String key);

        /** The contact's name of this number, or the number. */
        default String name(String number) {
            return number;
        }
    }

    /** What a page showed which counts as read once it is on the person's screen. */
    public static final class Read {
        private final java.util.Set<String> peers = new java.util.LinkedHashSet<>();
        private boolean recents;

        /** The numbers whose texts were listed. */
        public java.util.Set<String> peers() {
            return java.util.Collections.unmodifiableSet(peers);
        }

        /** Whether the recent calls were listed. */
        public boolean recents() {
            return recents;
        }
    }

    /**
     * {@code allowed}: the permissions of the installed app whose page this is, or -1 if the page is not one of an
     * installed secure app, which is filled with nothing.
     */
    public static WebPage fill(WebPage page, String screen, int allowed, Supplier<Source> source) {
        return fill(page, screen, allowed, source, new Read());
    }

    /** As {@link #fill(WebPage, String, int, Supplier)}, noting in {@code read} what was listed. */
    public static WebPage fill(WebPage page, String screen, int allowed, Supplier<Source> source, Read read) {
        var tools = page.tools();
        if (tools == null) return page;
        var fill = new PhoneFill(page, allowed, source, read);
        return fill.run(tools, screen);
    }

    /** The screen of a "name?a=1" target that this page has, or null. */
    public static boolean hasScreen(WebPage page, String target) {
        if (page == null || page.tools() == null || target == null) return false;
        var name = name(target);
        return page.tools().screens().stream().anyMatch(s -> s.id().equals(name));
    }

    private static String name(String target) {
        int mark = target.indexOf('?');
        return mark < 0 ? target : target.substring(0, mark);
    }

    private final WebPage page;
    private final int allowed;
    private final Supplier<Source> supplier;
    private Source source;
    private final Read read;
    private final List<Block> blocks = new ArrayList<>();
    private final List<Form> forms;

    private PhoneFill(WebPage page, int allowed, Supplier<Source> supplier, Read read) {
        this.read = read;
        this.page = page;
        this.allowed = allowed;
        this.supplier = supplier;
        this.forms = new ArrayList<>(page.forms());
    }

    private WebPage run(PageTools tools, String target) {
        var args = new HashMap<String, String>();
        int mark = target == null ? -1 : target.indexOf('?');
        if (mark >= 0) {
            var query = PhoneLink.query(target.substring(mark + 1));
            if (query != null) args.putAll(query);
        }
        int number = number(args.get("page"));
        args.put("page", Integer.toString(number));
        args.put("next", Integer.toString(number + 1));
        // The phone's own word for who a screen is about; a link cannot say it.
        args.remove("peer_name");
        var peer = args.get("peer");
        if (peer != null && !peer.isEmpty() && allowed > 0
                && (allowed & (PhoneTools.TEXTS | PhoneTools.CALLS)) != 0) {
            args.put("peer_name", clean(source().name(peer)));
        }
        var screens = tools.screens();
        PageTools.Screen current = null;
        if (!screens.isEmpty()) {
            var wanted = target == null ? "" : name(target);
            current = screens.stream().filter(s -> s.id().equals(wanted)).findFirst().orElse(screens.getFirst());
        }
        var replaced = new HashMap<Integer, Integer>();
        int size = page.blocks().size();
        for (int i = 0; i <= size; i++) {
            var here = current;
            int at = i;
            if (screens.stream().anyMatch(s -> s != here && at >= s.from() && at < s.to())) continue;
            boolean repeated = false;
            for (var list : tools.lists()) {
                if (list.from() != i || !shown(tools, list, current)) continue;
                repeat(list, args);
                if (list.to() > i) {
                    i = list.to() - 1;
                    repeated = true;
                    break;
                }
            }
            if (repeated || i >= size) continue;
            add(page.blocks().get(i), args, replaced);
        }
        return new WebPage(page.url(), page.status(), page.title(), page.error(), List.copyOf(blocks),
                List.copyOf(forms), null);
    }

    /** An empty list may sit at a screen's edge: it belongs to the screen it starts in. */
    private static boolean shown(PageTools tools, PageTools.Repeat list, PageTools.Screen current) {
        return tools.screens().stream().noneMatch(s -> s != current && list.from() >= s.from()
                && list.to() <= s.to() && list.from() < s.to());
    }

    private static int number(String text) {
        try {
            return Math.clamp(Integer.parseInt(text), 1, 1000);
        } catch (NumberFormatException e) {
            return 1;
        }
    }

    private Source source() {
        if (source == null) source = supplier.get();
        return source;
    }

    private void say(String text) {
        if (blocks.size() < MAX_BLOCKS) blocks.add(Block.text(Kind.TEXT, List.of(new Span(text, null))));
    }

    private void repeat(PageTools.Repeat list, Map<String, String> args) {
        int need = switch (list.of()) {
            case "contacts" -> PhoneTools.CONTACTS;
            case "recents" -> PhoneTools.CALLS;
            case "threads", "messages" -> PhoneTools.TEXTS;
            default -> 0;
        };
        if (allowed < 0) {
            say("Install this app to see this.");
            return;
        }
        if ((allowed & need) != need) {
            say(need == PhoneTools.CONTACTS ? "This app may not see your contacts."
                    : need == PhoneTools.CALLS ? "This app may not see your calls."
                            : "This app may not see your texts.");
            return;
        }
        var whom = plain(list.peer(), args);
        var rows = source().rows(list.of(), whom, plain(list.key(), args));
        if (list.of().equals("messages") && !whom.isEmpty()) read.peers.add(whom);
        if (list.of().equals("recents")) read.recents = true;
        int page = number(list.page().isEmpty() ? args.get("page") : plain(list.page(), args));
        int from = Math.min(rows.size(), (page - 1) * ROWS);
        int to = Math.min(rows.size(), from + ROWS);
        if (from == to) {
            say("Nothing here yet.");
            return;
        }
        for (var row : rows.subList(from, to)) {
            var values = new HashMap<>(args);
            row.forEach((name, value) -> values.put(name, clean(value)));
            var copies = new HashMap<Integer, Integer>();
            for (int i = list.from(); i < list.to() && blocks.size() < MAX_BLOCKS; i++) {
                add(this.page.blocks().get(i), values, copies);
            }
        }
    }

    private void add(Block block, Map<String, String> values, Map<Integer, Integer> copies) {
        if (blocks.size() >= MAX_BLOCKS) return;
        int form = block.form();
        if (block.kind() == Kind.FIELD && form >= 0 && form < page.forms().size()
                && PhoneTools.isAction(page.forms().get(form).action())) {
            var template = page.forms().get(form);
            var filled = filled(template, values);
            var known = copies.get(form);
            if (known == null) {
                // The first row writes over the template, later ones add their own copy.
                if (forms.get(form) == template) {
                    forms.set(form, filled);
                    known = form;
                } else {
                    forms.add(filled);
                    known = forms.size() - 1;
                }
                copies.put(block.form(), known);
            }
            form = known;
        }
        var spans = new ArrayList<Span>(block.spans().size());
        for (var span : block.spans()) {
            var link = span.link() == null ? null
                    : PhoneTools.isAction(span.link()) || span.link().startsWith("#") ? linked(span.link(), values)
                            : span.link();
            spans.add(new Span(plain(span.text(), values), link));
        }
        var rows = block.rows().stream().map(cells -> cells.stream().map(c -> plain(c, values)).toList()).toList();
        blocks.add(new Block(block.kind(), List.copyOf(spans), rows, block.picture(), form, block.field()));
    }

    private static Form filled(Form form, Map<String, String> values) {
        var fields = form.fields().stream().map(f -> new Field(f.name(), f.type(), plain(f.value(), values),
                plain(f.label(), values),
                f.options().stream().map(o -> new Option(plain(o.value(), values), plain(o.label(), values)))
                        .toList(),
                f.checked())).toList();
        return new Form(linked(form.action(), values), form.post(), fields);
    }

    /** Text stays text: a single pass, so a value which looks like a placeholder is shown as it is. */
    private static String plain(String template, Map<String, String> values) {
        return replace(template, values, false);
    }

    private static String linked(String template, Map<String, String> values) {
        return replace(template, values, true);
    }

    private static String replace(String template, Map<String, String> values, boolean encode) {
        if (template == null || template.indexOf('{') < 0) return template;
        var match = PhoneTools.PLACEHOLDER.matcher(template);
        var out = new StringBuilder();
        while (match.find()) {
            var value = values.get(match.group(1));
            // A name the screen or row does not have is blank.
            var put = value == null ? "" : encode ? PhoneTools.encode(value) : value;
            match.appendReplacement(out, java.util.regex.Matcher.quoteReplacement(put));
        }
        match.appendTail(out);
        return out.toString();
    }

    /** Without formatting codes and control characters, and not without end. */
    private static String clean(String value) {
        if (value == null) return "";
        var out = value.replaceAll("\u00A7.?", "").replaceAll("[\\p{Cntrl}\\p{Cf}]", " ");
        return out.length() <= MAX_VALUE ? out : out.substring(0, MAX_VALUE);
    }

    static Map<String, String> row(String... pairs) {
        var out = new LinkedHashMap<String, String>();
        for (int i = 0; i + 1 < pairs.length; i += 2) out.put(pairs[i], pairs[i + 1]);
        return out;
    }
}
