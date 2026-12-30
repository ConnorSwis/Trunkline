package dev.trunkline.mod.cell.web;

import java.util.ArrayList;
import java.util.Locale;

/** An {@code http(s)://host[:port]/path?query} URL on the in-game network. */
public record WebUrl(boolean secure, String host, int port, String path, String query) {
    public static final int MAX_LENGTH = 2048;

    /** Null if the text is not such a URL. A bare host name is accepted. */
    public static WebUrl parse(String text) {
        if (text == null) return null;
        var url = text.strip();
        if (url.isEmpty() || url.length() > MAX_LENGTH || url.chars().anyMatch(c -> c < 32 || c == 127)) return null;
        int scheme = url.indexOf("://");
        boolean secure = false;
        if (scheme >= 0 && url.substring(0, scheme).matches("[A-Za-z][A-Za-z0-9+.-]*")) {
            secure = url.substring(0, scheme).equalsIgnoreCase("https");
            if (!secure && !url.substring(0, scheme).equalsIgnoreCase("http")) return null;
            url = url.substring(scheme + 3);
        }
        int hash = url.indexOf('#');
        if (hash >= 0) url = url.substring(0, hash);
        int end = 0;
        while (end < url.length() && url.charAt(end) != '/' && url.charAt(end) != '?') end++;
        var authority = url.substring(0, end);
        var tail = url.substring(end);
        int port = secure ? 443 : 80;
        int colon = authority.indexOf(':');
        if (colon >= 0) {
            var digits = authority.substring(colon + 1);
            if (!digits.matches("[0-9]{1,5}")) return null;
            port = Integer.parseInt(digits);
            authority = authority.substring(0, colon);
        }
        var host = authority.toLowerCase(Locale.ROOT);
        if (host.endsWith(".")) host = host.substring(0, host.length() - 1);
        if (!host.matches("[a-z0-9_.-]{1,253}") || port < 1 || port > 65535) return null;
        int mark = tail.indexOf('?');
        var path = mark < 0 ? tail : tail.substring(0, mark);
        var query = mark < 0 ? null : escape(tail.substring(mark + 1));
        return new WebUrl(secure, host, port, path.isEmpty() ? "/" : escape(removeDots(path)), query);
    }

    /** A link as written on the page at this URL; null if it leads anywhere but to another such URL. */
    public WebUrl resolve(String reference) {
        if (reference == null || reference.length() > MAX_LENGTH) return null;
        var link = reference.strip();
        if (link.matches("(?s)[A-Za-z][A-Za-z0-9+.-]*:.*")) return parse(link);
        if (link.startsWith("//")) return parse(scheme() + ":" + link);
        int hash = link.indexOf('#');
        if (hash >= 0) link = link.substring(0, hash);
        if (link.isEmpty()) return this;
        var authority = scheme() + "://" + host + ":" + port;
        if (link.startsWith("?")) return parse(authority + path + link);
        if (link.startsWith("/")) return parse(authority + link);
        return parse(authority + path.substring(0, path.lastIndexOf('/') + 1) + link);
    }

    public String scheme() {
        return secure ? "https" : "http";
    }

    public WebUrl withQuery(String next) {
        return new WebUrl(secure, host, port, path, next);
    }

    private static String removeDots(String path) {
        var segments = path.split("/", -1);
        var kept = new ArrayList<String>();
        for (int i = 1; i < segments.length; i++) {
            boolean last = i == segments.length - 1;
            switch (segments[i]) {
                case "." -> {
                    if (last) kept.add("");
                }
                case ".." -> {
                    if (!kept.isEmpty()) kept.removeLast();
                    if (last) kept.add("");
                }
                default -> kept.add(segments[i]);
            }
        }
        return "/" + String.join("/", kept);
    }

    private static String escape(String part) {
        var out = new StringBuilder();
        for (var b : part.getBytes(java.nio.charset.StandardCharsets.UTF_8)) {
            char c = (char) (b & 0xFF);
            if (c < 128 && (Character.isLetterOrDigit(c) || "-._~!$&'()*+,;=:@/%?".indexOf(c) >= 0)) out.append(c);
            else out.append(String.format("%%%02X", b & 0xFF));
        }
        return out.toString();
    }

    @Override
    public String toString() {
        return scheme() + "://" + host + (port == (secure ? 443 : 80) ? "" : ":" + port) + path
                + (query == null ? "" : "?" + query);
    }
}
