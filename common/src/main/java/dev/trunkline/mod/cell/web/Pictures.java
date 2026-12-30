package dev.trunkline.mod.cell.web;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** nfp and bimg pictures from untrusted servers, parsed as data with fixed limits; nothing is ever run. */
public final class Pictures {
    public static final int MAX_BYTES = 32 * 1024;
    public static final int MAX_WIDTH = 164;
    public static final int MAX_HEIGHT = 81;
    private static final int MAX_DEPTH = 6;
    private static final int MAX_VALUES = 4000;

    private Pictures() {
    }

    /** "nfp" or "bimg" for a content type or path, or null. */
    public static String kind(String contentType, String path) {
        if (contentType != null && contentType.startsWith("image/nfp")) return "nfp";
        if (contentType != null && contentType.startsWith("image/bimg")) return "bimg";
        if (path != null && path.endsWith(".nfp")) return "nfp";
        if (path != null && path.endsWith(".bimg")) return "bimg";
        return null;
    }

    /** Null for anything damaged or too large. */
    public static WebPage.Picture parse(String kind, String source) {
        if (source.length() > MAX_BYTES) return null;
        try {
            return "nfp".equals(kind) ? nfp(source) : "bimg".equals(kind) ? bimg(source) : null;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static String colours(String line, int width) {
        var out = new StringBuilder(width);
        for (int i = 0; i < width; i++) {
            char c = i < line.length() ? Character.toLowerCase(line.charAt(i)) : ' ';
            out.append(c >= '0' && c <= '9' || c >= 'a' && c <= 'f' ? c : ' ');
        }
        return out.toString();
    }

    private static WebPage.Picture nfp(String source) {
        var lines = new ArrayList<>(List.of(source.replace("\r", "").split("\n", -1)));
        while (!lines.isEmpty() && lines.getLast().isBlank()) lines.removeLast();
        int width = lines.stream().mapToInt(String::length).max().orElse(0);
        if (lines.isEmpty() || width == 0 || width > MAX_WIDTH || lines.size() > MAX_HEIGHT) return null;
        var text = new ArrayList<String>();
        var fg = new ArrayList<String>();
        var bg = new ArrayList<String>();
        for (var line : lines) {
            text.add(" ".repeat(width));
            fg.add("0".repeat(width));
            bg.add(colours(line, width));
        }
        return new WebPage.Picture(width, lines.size(), List.copyOf(text), List.copyOf(fg), List.copyOf(bg));
    }

    private static WebPage.Picture bimg(String source) {
        var parser = new Literal(source);
        if (!(parser.value(0) instanceof Map<?, ?> data) || !(data.get(1L) instanceof Map<?, ?> frame)) return null;
        parser.end();
        var text = new ArrayList<String>();
        var fg = new ArrayList<String>();
        var bg = new ArrayList<String>();
        int width = -1;
        for (long row = 1; frame.get(row) != null; row++) {
            if (row > MAX_HEIGHT || !(frame.get(row) instanceof Map<?, ?> line)
                    || !(line.get(1L) instanceof String t) || !(line.get(2L) instanceof String f)
                    || !(line.get(3L) instanceof String b) || f.length() != t.length() || b.length() != t.length()) {
                return null;
            }
            if (width < 0) width = t.length();
            if (t.length() != width || width == 0 || width > MAX_WIDTH) return null;
            var clean = new StringBuilder(width);
            // 128..159 are the drawing characters of computers.
            t.chars().forEach(c -> clean.append(c < 32 || c > 126 && c < 128 || c >= 160 ? ' ' : (char) c));
            text.add(clean.toString());
            fg.add(colours(f, width));
            bg.add(colours(b, width));
        }
        if (text.isEmpty()) return null;
        return new WebPage.Picture(width, text.size(), List.copyOf(text), List.copyOf(fg), List.copyOf(bg));
    }

    /** The subset of textutils.serialise output a bimg needs: tables, strings, numbers and booleans. */
    private static final class Literal {
        private final String s;
        private int at;
        private int values;

        Literal(String source) {
            s = source;
        }

        private static IllegalArgumentException bad() {
            return new IllegalArgumentException("not a bimg file");
        }

        private char peek() {
            while (at < s.length()) {
                if (Character.isWhitespace(s.charAt(at))) {
                    at++;
                } else if (s.startsWith("--", at)) {
                    while (at < s.length() && s.charAt(at) != '\n') at++;
                } else {
                    return s.charAt(at);
                }
            }
            return 0;
        }

        void end() {
            if (peek() != 0) throw bad();
        }

        private boolean eat(char c) {
            if (peek() != c) return false;
            at++;
            return true;
        }

        private String text() {
            char quote = s.charAt(at++);
            var out = new StringBuilder();
            while (at < s.length()) {
                char c = s.charAt(at++);
                if (c == quote) return out.toString();
                if (c == '\n') break;
                if (c != '\\') {
                    out.append(c);
                    continue;
                }
                if (at >= s.length()) break;
                char next = s.charAt(at);
                if (next >= '0' && next <= '9') {
                    int code = 0;
                    for (int i = 0; i < 3 && at < s.length() && Character.isDigit(s.charAt(at)); i++) {
                        code = code * 10 + s.charAt(at++) - '0';
                    }
                    if (code > 255) throw bad();
                    out.append((char) code);
                } else if (next == 'x' && at + 3 <= s.length()) {
                    out.append((char) Integer.parseInt(s.substring(at + 1, at + 3), 16));
                    at += 3;
                } else {
                    out.append(switch (next) {
                        case 'n', '\n' -> '\n';
                        case 't' -> '\t';
                        case 'r' -> '\r';
                        case 'a', 'b', 'f', 'v' -> ' ';
                        case '"', '\'', '\\' -> next;
                        default -> throw bad();
                    });
                    at++;
                }
            }
            throw bad();
        }

        Object value(int depth) {
            if (++values > MAX_VALUES) throw bad();
            char c = peek();
            if (c == '"' || c == '\'') return text();
            if (c == '{') {
                if (depth >= MAX_DEPTH) throw bad();
                at++;
                var out = new LinkedHashMap<Object, Object>();
                long index = 1;
                while (!eat('}')) {
                    Object key = null;
                    if (eat('[')) {
                        key = value(depth + 1);
                        if (!eat(']') || !eat('=')) throw bad();
                    } else if (Character.isLetter(peek())) {
                        int start = at;
                        while (at < s.length() && (Character.isLetterOrDigit(s.charAt(at)) || s.charAt(at) == '_')) at++;
                        var word = s.substring(start, at);
                        if (eat('=')) key = word;
                        else at = start;
                    }
                    var item = value(depth + 1);
                    out.put(key != null ? key : index++, item);
                    if (!eat(',') && !eat(';') && peek() != '}') throw bad();
                }
                return out;
            }
            int start = at;
            while (at < s.length() && (Character.isLetterOrDigit(s.charAt(at)) || "+-.".indexOf(s.charAt(at)) >= 0)) at++;
            var word = s.substring(start, at);
            if (word.equals("true") || word.equals("false")) return word.equals("true");
            if (word.matches("-?[0-9]{1,9}")) return Long.parseLong(word);
            if (word.matches("-?[0-9.]{1,20}([eE][+-]?[0-9]{1,3})?")) return word;
            throw bad();
        }
    }
}
