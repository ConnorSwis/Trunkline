package dev.trunkline.mod;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * The wrench tag names the common tags and two other mods' wrenches, all optional: a required entry naming a tag nobody defines (Fabric
 * defines no wrench tag) would leave the whole tag empty.
 */
class WrenchTagTest {
    @Test
    void theWrenchTagHoldsTheCommonTagsAsOptionalEntries() throws IOException {
        var tag = JsonParser.parseString(Files.readString(
                Path.of("src/main/resources/data/trunkline/tags/item/wrenches.json"))).getAsJsonObject();
        assertFalse(tag.get("replace").getAsBoolean());
        var ids = new ArrayList<String>();
        for (var value : tag.getAsJsonArray("values")) {
            assertFalse(value.getAsJsonObject().get("required").getAsBoolean(), value.toString());
            ids.add(value.getAsJsonObject().get("id").getAsString());
        }
        // The last two are wrenches which are in none of the common tags (internet contract section 14a).
        assertEquals(List.of("#c:tools/wrench", "#c:wrenches", "#c:tools/wrenches", "immersiveengineering:hammer",
                "techreborn:wrench"), ids);
    }
}
