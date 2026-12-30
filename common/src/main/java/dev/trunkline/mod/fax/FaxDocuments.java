package dev.trunkline.mod.fax;

import dan200.computercraft.api.media.PrintoutContents;
import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.fax.FaxDocument;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.item.ItemStack;

/**
 * Reads the document in a slot: text and page breaks only, never any other data of the item. The item stays as
 * it is.
 */
public final class FaxDocuments {
    /** Lines of one page of a CC: Tweaked printout. */
    private static final int PRINTOUT_LINES = 21;

    private FaxDocuments() {
    }

    /**
     * The document, or null if the stack holds none. Throws {@code too_long} for more than 16 pages or a page
     * over 8 KiB, and {@code empty} for no text at all.
     */
    public static FaxDocument read(ItemStack stack) {
        var page = stack.get(FaxPageItem.CONTENT);
        if (page != null) return document(page.title(), List.of(page.text()));
        var book = stack.get(DataComponents.WRITTEN_BOOK_CONTENT);
        if (book != null) {
            var pages = new ArrayList<String>();
            for (var content : book.pages()) {
                if (pages.size() > FaxDocument.MAX_PAGES) break;
                pages.add(content.raw().getString(FaxDocument.MAX_PAGE_BYTES + 1));
            }
            return document(book.title().raw(), pages);
        }
        var printout = PrintoutContents.get(stack);
        if (printout == null) return null;
        var lines = printout.getTextLines().limit((long) PRINTOUT_LINES * (FaxDocument.MAX_PAGES + 1))
                .map(String::stripTrailing).toList();
        var pages = new ArrayList<String>();
        for (int i = 0; i < lines.size(); i += PRINTOUT_LINES) {
            pages.add(String.join("\n", lines.subList(i, Math.min(lines.size(), i + PRINTOUT_LINES))).stripTrailing());
        }
        return document(printout.getTitle(), pages);
    }

    /** Typed text cut into pages at line ends. Throws rather than leave any of it out. */
    static FaxDocument written(String title, String text) {
        var clean = FaxDocument.clean(text).strip();
        if (clean.isEmpty()) throw new NetException("empty", "there is no text to send");
        var pages = new ArrayList<String>();
        while (!clean.isEmpty() && pages.size() < FaxDocument.MAX_PAGES) {
            int cut = Math.min(clean.length(), 2000);
            if (cut < clean.length()) {
                int line = clean.lastIndexOf('\n', cut);
                if (line > cut / 2) cut = line;
                else if (Character.isHighSurrogate(clean.charAt(cut - 1))) cut--;
            }
            pages.add(clean.substring(0, cut));
            clean = clean.substring(cut).strip();
        }
        var document = new FaxDocument(FaxDocument.cleanTitle(title), pages);
        if (!clean.isEmpty() || !document.valid()) throw new NetException("too_long", "the text is too long");
        return document;
    }

    /** Pages given one by one, as a program does: each is cleaned, none is cut or dropped. */
    static FaxDocument pages(String title, List<String> raw) {
        return document(title, raw);
    }

    private static FaxDocument document(String title, List<String> raw) {
        var pages = new ArrayList<String>();
        for (var text : raw) pages.add(FaxDocument.clean(text));
        while (!pages.isEmpty() && pages.getLast().isBlank()) pages.removeLast();
        if (pages.isEmpty()) throw new NetException("empty", "there is no text to send");
        var document = new FaxDocument(FaxDocument.cleanTitle(title), pages);
        if (!document.valid()) throw new NetException("too_long", "at most 16 pages of 8 KiB");
        return document;
    }
}
