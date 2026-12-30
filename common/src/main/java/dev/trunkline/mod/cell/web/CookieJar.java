package dev.trunkline.mod.cell.web;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/** The cookies of one phone: scoped to the exact host, bounded in number and size; the oldest go first. */
public final class CookieJar {
    public static final int MAX_COOKIES = 32;
    public static final int MAX_NAME_VALUE = 1024;
    private static final Pattern NAME = Pattern.compile("[\\x21-\\x7e&&[^=;,\"]]{1,128}");

    /** {@code expires} is in epoch seconds; 0 keeps it until the jar is full. */
    public record Cookie(String host, String name, String value, String path, long expires, boolean secure) {
        public Cookie(String host, String name, String value, String path, long expires) {
            this(host, name, value, path, expires, false);
        }
    }

    private final List<Cookie> cookies = new ArrayList<>();

    public List<Cookie> all() {
        return List.copyOf(cookies);
    }

    private void remove(Cookie cookie) {
        cookies.removeIf(c -> c.host().equals(cookie.host()) && c.name().equals(cookie.name())
                && c.path().equals(cookie.path()));
    }

    public void add(Cookie cookie) {
        remove(cookie);
        cookies.add(cookie);
        while (cookies.size() > MAX_COOKIES) cookies.removeFirst();
    }

    /** Whether a cookie of this host is kept. */
    public boolean holds(String host) {
        return cookies.stream().anyMatch(c -> c.host().equals(host));
    }

    /** The host changed hands, or its app was removed: nothing made for it is sent again. */
    public void removeHost(String host) {
        cookies.removeIf(c -> c.host().equals(host));
    }

    public void clear() {
        cookies.clear();
    }

    public void store(String host, String line, long now) {
        store(host, line, now, false);
    }

    /**
     * One {@code Set-Cookie} line from {@code host}. {@code https} says how it arrived: a plain page can neither
     * set, replace nor remove a {@code Secure} cookie.
     */
    public void store(String host, String line, long now, boolean https) {
        if (line.length() > 4096) return;
        var parts = line.split(";");
        // ";" splits into nothing at all.
        if (parts.length == 0) return;
        int equals = parts[0].indexOf('=');
        if (equals < 0) return;
        var name = parts[0].substring(0, equals).strip();
        var value = parts[0].substring(equals + 1).strip();
        if (!NAME.matcher(name).matches() || value.length() > MAX_NAME_VALUE
                || !value.chars().allMatch(c -> c >= 0x20 && c <= 0x7e)) {
            return;
        }
        var path = "/";
        long expires = 0;
        boolean drop = false;
        boolean secure = false;
        for (int i = 1; i < parts.length; i++) {
            var attribute = parts[i].strip();
            if (attribute.equalsIgnoreCase("secure")) secure = true;
            int at = attribute.indexOf('=');
            if (at < 0) continue;
            var key = attribute.substring(0, at).strip();
            var text = attribute.substring(at + 1).strip();
            if (key.equalsIgnoreCase("path") && text.startsWith("/") && text.length() <= 256) path = text;
            if (key.equalsIgnoreCase("max-age") && text.matches("-?[0-9]{1,9}")) {
                long age = Long.parseLong(text);
                drop = age <= 0;
                expires = now + age;
            }
        }
        if (!https) {
            var at = path;
            if (secure || cookies.stream().anyMatch(c -> c.secure() && c.host().equals(host) && c.name().equals(name)
                    && c.path().equals(at))) {
                return;
            }
        }
        var cookie = new Cookie(host, name, value, path, expires, secure);
        // A deletion must not make room for what it deletes: that would evict another cookie.
        if (drop) remove(cookie);
        else add(cookie);
    }

    /** The {@code Cookie} header for a plain request, or null. */
    public String header(String host, String path, long now) {
        return header(host, path, now, false);
    }

    /** As {@link #header(String, String, long)}; {@code Secure} cookies go only over https. */
    public String header(String host, String path, long now, boolean https) {
        cookies.removeIf(c -> c.expires() > 0 && c.expires() <= now);
        var out = new StringBuilder();
        for (var cookie : cookies) {
            var prefix = cookie.path();
            boolean matches = cookie.host().equals(host) && path.startsWith(prefix)
                    && (path.length() == prefix.length() || prefix.endsWith("/") || path.charAt(prefix.length()) == '/');
            if (!matches || cookie.secure() && !https || out.length() > 4096) continue;
            if (out.length() > 0) out.append("; ");
            out.append(cookie.name()).append('=').append(cookie.value());
        }
        return out.length() == 0 ? null : out.toString();
    }
}
