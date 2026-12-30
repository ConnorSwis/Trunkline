package dev.trunkline.client.phone;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.trunkline.mod.gui.phone.PhoneView;
import java.util.List;
import org.junit.jupiter.api.Test;

class TypedPageTest {
    private static final List<PhoneView.FormRow> FORM = List.of(new PhoneView.FormRow(
            List.of(new PhoneView.FieldRow("text", "text", "", "Note", List.of(), false))));

    private static PhoneView.WebRow web(String address, String error, int status, boolean loading,
            List<PhoneView.FormRow> forms, int answered) {
        return new PhoneView.WebRow(address, "", error, status, loading, false, false, List.of(), forms, "",
                List.of(), 1, List.of(), List.of(), "", answered);
    }

    @Test
    void typedTextStaysUntilAnotherPageOrAnAnswerArrives() {
        var tab = new TypedPage();
        var page = web("http://a.craft/", "", 200, false, FORM, 0);
        tab.arrived(page);
        tab.fields.put("f0-0", "iron");

        tab.arrived(page);
        assertEquals("iron", tab.fields.get("f0-0"), "the same page again");
        tab.arrived(web("http://a.craft/post", "", 200, true, FORM, 0));
        assertEquals("iron", tab.fields.get("f0-0"), "while it is being sent");
        tab.arrived(web("http://a.craft/post", "timeout", 0, false, List.of(), 0));
        tab.arrived(web("http://a.craft/post", "", 500, false, List.of(), 0));
        tab.arrived(page);
        assertEquals("iron", tab.fields.get("f0-0"), "after a failed send");

        tab.arrived(web("http://a.craft/", "", 200, false, FORM, 1));
        assertEquals(null, tab.fields.get("f0-0"), "a new answer shows its own values");

        tab.fields.put("f0-0", "gold");
        tab.arrived(web("http://a.craft/about", "", 200, false, List.of(), 1));
        assertEquals(null, tab.fields.get("f0-0"), "another page");
    }
}
