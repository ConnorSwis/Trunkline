package dev.trunkline.mod;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import org.junit.jupiter.api.Test;

/** Properties of the resource files which the eye would otherwise have to check. */
class AssetTest {
    private static final Path RESOURCES = Path.of("src/main/resources");

    private static JsonObject json(String path) throws IOException {
        return JsonParser.parseString(Files.readString(RESOURCES.resolve(path))).getAsJsonObject();
    }

    @Test
    void everyRecipeHasAnAdvancementWhichUnlocksIt() throws IOException {
        var missing = new ArrayList<String>();
        int recipes = 0;
        try (var files = Files.list(RESOURCES.resolve("data/trunkline/recipe"))) {
            for (var file : files.sorted().toList()) {
                recipes++;
                var name = file.getFileName().toString();
                var advancement = "data/trunkline/advancement/recipes/" + name;
                if (!Files.exists(RESOURCES.resolve(advancement))) {
                    missing.add(name);
                    continue;
                }
                var rewards = json(advancement).getAsJsonObject("rewards").getAsJsonArray("recipes");
                assertEquals("trunkline:" + name.replace(".json", ""), rewards.get(0).getAsString());
            }
        }
        assertTrue(recipes > 0 && missing.isEmpty(), "no advancement for " + missing);
    }

    /** A mast stacked on a tower stands on four legs, so the tower's top must have something under each. */
    @Test
    void theRadioTowerReachesEveryLegOfAMast() throws IOException {
        var tower = json("assets/trunkline/models/block/radio_tower.json").getAsJsonArray("elements");
        for (var leg : json("assets/trunkline/models/block/tower_mast.json").getAsJsonArray("elements")) {
            var from = leg.getAsJsonObject().getAsJsonArray("from");
            var to = leg.getAsJsonObject().getAsJsonArray("to");
            if (from.get(1).getAsInt() != 0) continue; // not standing on the block below
            boolean met = false;
            for (var element : tower) {
                var low = element.getAsJsonObject().getAsJsonArray("from");
                var high = element.getAsJsonObject().getAsJsonArray("to");
                met |= high.get(1).getAsInt() == 16 && low.get(0).getAsInt() <= from.get(0).getAsInt()
                        && high.get(0).getAsInt() >= to.get(0).getAsInt()
                        && low.get(2).getAsInt() <= from.get(2).getAsInt()
                        && high.get(2).getAsInt() >= to.get(2).getAsInt();
            }
            assertTrue(met, "nothing under the mast leg at " + from);
        }
    }

    /** Nothing stands out of the tower's cabinet, whatever it shows: the antennas belong to the top mast. */
    @Test
    void theRadioTowerCabinetCarriesNothing() throws IOException {
        for (var part : json("assets/trunkline/blockstates/radio_tower.json").getAsJsonArray("multipart")) {
            var model = part.getAsJsonObject().getAsJsonObject("apply").get("model").getAsString();
            var path = "assets/trunkline/models/" + model.substring(model.indexOf(':') + 1) + ".json";
            for (var element : json(path).getAsJsonArray("elements")) {
                for (var corner : new String[] { "from", "to" }) {
                    for (var value : element.getAsJsonObject().getAsJsonArray(corner)) {
                        assertTrue(value.getAsDouble() > -0.1 && value.getAsDouble() < 16.1,
                                model + " reaches out of its block: " + element);
                    }
                }
            }
        }
    }
}
