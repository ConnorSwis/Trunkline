package dev.trunkline.core.json;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Small strict JSON codec for untrusted input: bounded size and nesting. Values are
 * {@code Map<String,Object>}, {@code List<Object>}, {@code String}, {@code Long}, {@code Double},
 * {@code Boolean} and {@code null}.
 */
public final class Json {
    public static final int MAX_DEPTH = 16;

    /** Malformed or over-limit JSON. */
    public static final class JsonException extends RuntimeException {
        public JsonException(String message) {
            super(message);
        }
    }

    private final String text;
    private int at;

    private Json(String text) {
        this.text = text;
    }

    /** Parses strict UTF-8 bytes of at most {@code maxBytes}. */
    public static Object parse(byte[] utf8, int maxBytes) {
        if (utf8.length > maxBytes) throw new JsonException("too large");
        try {
            return parse(StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(utf8)).toString(), maxBytes);
        } catch (CharacterCodingException e) {
            throw new JsonException("not UTF-8");
        }
    }

    public static Object parse(String text, int maxChars) {
        if (text.length() > maxChars) throw new JsonException("too large");
        var parser = new Json(text);
        var value = parser.value(0);
        parser.space();
        if (parser.at != text.length()) throw new JsonException("trailing characters");
        return value;
    }

    private void space() {
        while (at < text.length() && " \t\r\n".indexOf(text.charAt(at)) >= 0) at++;
    }

    private char next() {
        if (at >= text.length()) throw new JsonException("unexpected end");
        return text.charAt(at++);
    }

    private void expect(char c) {
        if (next() != c) throw new JsonException("expected " + c);
    }

    private boolean eat(char c) {
        if (at < text.length() && text.charAt(at) == c) {
            at++;
            return true;
        }
        return false;
    }

    private Object value(int depth) {
        space();
        char c = next();
        if (c == '{' || c == '[') {
            if (depth >= MAX_DEPTH) throw new JsonException("nested too deeply");
            return c == '{' ? object(depth + 1) : array(depth + 1);
        }
        if (c == '"') return string();
        if (c == '-' || (c >= '0' && c <= '9')) return number();
        at--;
        if (text.startsWith("true", at)) {
            at += 4;
            return Boolean.TRUE;
        }
        if (text.startsWith("false", at)) {
            at += 5;
            return Boolean.FALSE;
        }
        if (text.startsWith("null", at)) {
            at += 4;
            return null;
        }
        throw new JsonException("unexpected character");
    }

    private Map<String, Object> object(int depth) {
        var out = new LinkedHashMap<String, Object>();
        space();
        if (eat('}')) return out;
        while (true) {
            space();
            expect('"');
            var key = string();
            space();
            expect(':');
            if (out.containsKey(key)) throw new JsonException("duplicate key");
            out.put(key, value(depth));
            space();
            if (eat('}')) return out;
            expect(',');
        }
    }

    private List<Object> array(int depth) {
        var out = new ArrayList<Object>();
        space();
        if (eat(']')) return out;
        while (true) {
            out.add(value(depth));
            space();
            if (eat(']')) return out;
            expect(',');
        }
    }

    private String string() {
        var out = new StringBuilder();
        while (true) {
            char c = next();
            if (c == '"') return out.toString();
            if (c < 0x20) throw new JsonException("control character in string");
            if (c != '\\') {
                out.append(c);
                continue;
            }
            char e = next();
            switch (e) {
                case '"', '\\', '/' -> out.append(e);
                case 'b' -> out.append('\b');
                case 'f' -> out.append('\f');
                case 'n' -> out.append('\n');
                case 'r' -> out.append('\r');
                case 't' -> out.append('\t');
                case 'u' -> {
                    int code = 0;
                    for (int i = 0; i < 4; i++) {
                        int digit = Character.digit(next(), 16);
                        if (digit < 0) throw new JsonException("bad escape");
                        code = code << 4 | digit;
                    }
                    out.append((char) code);
                }
                default -> throw new JsonException("bad escape");
            }
        }
    }

    private boolean digits() {
        int start = at;
        while (at < text.length() && text.charAt(at) >= '0' && text.charAt(at) <= '9') at++;
        return at > start;
    }

    private Object number() {
        int start = at - 1;
        at = start;
        eat('-');
        if (!eat('0') && !digits()) throw new JsonException("bad number");
        boolean integral = true;
        if (eat('.')) {
            integral = false;
            if (!digits()) throw new JsonException("bad number");
        }
        if (eat('e') || eat('E')) {
            integral = false;
            if (!eat('+')) eat('-');
            if (!digits()) throw new JsonException("bad number");
        }
        var literal = text.substring(start, at);
        if (literal.length() > 32) throw new JsonException("number too long");
        if (integral && literal.length() < 19) return Long.parseLong(literal);
        double value = Double.parseDouble(literal);
        if (!Double.isFinite(value)) throw new JsonException("number out of range");
        return value;
    }

    public static String write(Object value) {
        var out = new StringBuilder();
        write(out, value, 0);
        return out.toString();
    }

    public static byte[] writeBytes(Object value) {
        return write(value).getBytes(StandardCharsets.UTF_8);
    }

    private static void write(StringBuilder out, Object value, int depth) {
        if (depth > MAX_DEPTH) throw new JsonException("nested too deeply");
        switch (value) {
            case null -> out.append("null");
            case String s -> quote(out, s);
            case Boolean b -> out.append(b.booleanValue());
            case Double d -> {
                if (!Double.isFinite(d)) throw new JsonException("number out of range");
                out.append(d.doubleValue());
            }
            case Number n -> out.append(n.longValue());
            case Map<?, ?> map -> {
                out.append('{');
                var first = true;
                for (var entry : map.entrySet()) {
                    if (!first) out.append(',');
                    first = false;
                    quote(out, String.valueOf(entry.getKey()));
                    out.append(':');
                    write(out, entry.getValue(), depth + 1);
                }
                out.append('}');
            }
            case Iterable<?> list -> {
                out.append('[');
                var first = true;
                for (var child : list) {
                    if (!first) out.append(',');
                    first = false;
                    write(out, child, depth + 1);
                }
                out.append(']');
            }
            default -> throw new JsonException("unsupported value");
        }
    }

    private static void quote(StringBuilder out, String s) {
        out.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '"' || c == '\\') out.append('\\').append(c);
            else if (c == '\n') out.append("\\n");
            else if (c == '\r') out.append("\\r");
            else if (c == '\t') out.append("\\t");
            else if (c < 0x20) out.append(String.format("\\u%04x", (int) c));
            else out.append(c);
        }
        out.append('"');
    }
}
