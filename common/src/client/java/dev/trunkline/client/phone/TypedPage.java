package dev.trunkline.client.phone;

import dev.trunkline.mod.gui.phone.PhoneView;
import java.util.HashMap;
import java.util.Map;

/** What one browser tab has of its own on this side: typed form text and how far down it was. */
final class TypedPage {
    /** The address and forms the fields belong to. */
    private String page = "";
    private int answered;
    final Map<String, String> fields = new HashMap<>();
    String address = "";
    double scroll;

    /**
     * A new view of the tab. What was typed into one page's form, passwords included, never fills another's, and a
     * page which answers a form shows its own values. It stays while a page loads, when the same page arrives
     * again, and when a send fails.
     */
    void arrived(PhoneView.WebRow web) {
        if (web.address().isEmpty() || web.loading()) return;
        boolean failed = !web.error().isEmpty() || web.status() >= 400;
        if (failed && web.forms().isEmpty()) return;
        // Only the forms which go to the site say which page this is: a new row in a list is not another page.
        var key = web.address() + "#" + web.screen()
                + SensePages.shape(web.forms().stream().filter(f -> f.action().isEmpty()).toList());
        if (key.equals(page) && web.answered() == answered) return;
        fields.clear();
        page = key;
        answered = web.answered();
    }
}
