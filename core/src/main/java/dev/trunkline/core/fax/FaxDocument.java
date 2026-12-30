package dev.trunkline.core.fax;

import dev.trunkline.core.security.Crypto;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** What a fax carries: a title and pages of plain text (docs/protocols/phone.md). Nothing else. */
public record FaxDocument(String title, List<String> pages) {
    public static final int MAX_PAGES = 16;
    public static final int MAX_PAGE_BYTES = 8192;
    public static final int MAX_TITLE = 64;

    public FaxDocument {
        pages = List.copyOf(pages);
    }

    /** Whether it may be sent or stored: 1..16 clean pages of at most 8 KiB and a clean title. */
    public boolean valid() {
        return title != null && title.length() <= MAX_TITLE && title.equals(clean(title)) && title.indexOf('\n') < 0
                && !pages.isEmpty() && pages.size() <= MAX_PAGES && pages.stream().allMatch(FaxDocument::isPage);
    }

    public static boolean isPage(String page) {
        return page != null && page.length() <= MAX_PAGE_BYTES
                && page.getBytes(StandardCharsets.UTF_8).length <= MAX_PAGE_BYTES && page.equals(clean(page));
    }

    /** The text without control characters (newlines stay), formatting signs and broken characters. */
    public static String clean(String text) {
        if (text == null) return "";
        var out = new StringBuilder(text.length());
        text.codePoints().forEach(c -> {
            if (c == '\n' || !Character.isISOControl(c) && c != '\u00a7' && (c < 0xD800 || c > 0xDFFF)) {
                out.appendCodePoint(c);
            }
        });
        return out.toString();
    }

    /** A title made to fit, on one line. */
    public static String cleanTitle(String text) {
        var out = clean(text).replace('\n', ' ').strip();
        if (out.length() <= MAX_TITLE) return out;
        return clean(out.substring(0, MAX_TITLE));
    }

    /** SHA-256 (hex) over the title and every page, each with its length, so that nothing can be moved. */
    public String hash() {
        var bytes = new ByteArrayOutputStream();
        bytes.writeBytes("trunkline-fax-v1\n".getBytes(StandardCharsets.UTF_8));
        var parts = new ArrayList<String>();
        parts.add(title);
        parts.addAll(pages);
        for (var part : parts) {
            var data = part.getBytes(StandardCharsets.UTF_8);
            for (int shift = 24; shift >= 0; shift -= 8) bytes.write(data.length >>> shift);
            bytes.writeBytes(data);
        }
        return Crypto.toHex(Crypto.sha256(bytes.toByteArray()));
    }
}
