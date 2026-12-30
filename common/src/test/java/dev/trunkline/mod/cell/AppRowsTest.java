package dev.trunkline.mod.cell;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.UUID;
import org.junit.jupiter.api.Test;

/** What an app's phone list says of others. */
class AppRowsTest {
    @Test
    void whoIsNotProvenIsNeverCalledByAContactsName() {
        var data = new PhoneData(UUID.randomUUID());
        data.saveContact(new PhoneData.Contact(0, "Ann", "101", ""));
        // Anybody can claim to be 101.
        data.addIncoming("n1", "101", "send the money", 5, false, "10.0.0.7");
        data.addRecent("101", false, false, 6, 0, false);
        var rows = new AppRows(data, null, "1");
        for (var of : new String[] {"threads", "messages", "recents"}) {
            var row = rows.rows(of, "101", "").getFirst();
            assertEquals("101", row.get("name"), of);
            assertEquals("(unverified)", row.get("mark"), of);
        }
        data.addIncoming("n2", "101", "it is me", 7, true, "10.0.0.8", true);
        data.addRecent("101", false, false, 8, 0, true);
        for (var of : new String[] {"threads", "messages", "recents"}) {
            assertEquals("Ann", rows.rows(of, "101", "").getFirst().get("name"), of);
        }
    }

    @Test
    void aConversationSaysWhenItsNewestTextDidNotGo() {
        var data = new PhoneData(UUID.randomUUID());
        var rows = new AppRows(data, null, "1");
        var sent = data.addOutgoing("o1", "101", "are you there", 5);
        assertEquals("", rows.rows("threads", "", "").getFirst().get("state"));
        data.deliveryOf(sent.key(), PhoneData.Delivery.FAILED, "no_number");
        assertEquals("not sent", rows.rows("threads", "", "").getFirst().get("state"));
        data.addIncoming("n3", "101", "here", 9, true, "10.0.0.8", true);
        assertEquals("", rows.rows("threads", "", "").getFirst().get("state"));
    }
}
