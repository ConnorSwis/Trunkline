package dev.trunkline.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;

/** Which lamps are lit, by model and by quad, and that the models allow telling it from a quad. */
class LightModelsTest {
    private static final Path MODELS = Path.of("src/main/resources/assets/trunkline/models");

    private static ResourceLocation id(String path) {
        return ResourceLocation.fromNamespaceAndPath("trunkline", path);
    }

    @Test
    void theLampsButTheDarkOnesAreLit() {
        assertTrue(LightModels.lit(id("block/lights/router_idle")));
        assertFalse(LightModels.lit(id("block/lights/router_off")));
        assertFalse(LightModels.lit(id("block/router")));
        assertTrue(LightModels.litQuad(false, id("block/lights/router_idle")));
        assertTrue(LightModels.litQuad(false, id("block/tower_mast")));
        assertFalse(LightModels.litQuad(false, id("block/lights/router_off")));
        assertFalse(LightModels.litQuad(true, id("block/tower_mast")));
    }

    @Test
    void onlyTheLampModelsAreUnshadedAndTheyAreWholly() throws IOException {
        var wrong = new ArrayList<String>();
        int lamps = 0;
        try (var files = Files.walk(MODELS)) {
            for (var file : files.filter(f -> f.toString().endsWith(".json")).sorted().toList()) {
                var model = JsonParser.parseString(Files.readString(file)).getAsJsonObject();
                if (!model.has("elements")) continue;
                boolean lamp = file.getParent().endsWith("lights");
                for (var element : model.getAsJsonArray("elements")) {
                    var shade = element.getAsJsonObject().get("shade");
                    boolean unshaded = shade != null && !shade.getAsBoolean();
                    if (unshaded != lamp) wrong.add(MODELS.relativize(file).toString());
                    if (lamp) lamps++;
                }
            }
        }
        assertTrue(lamps > 0);
        assertEquals(List.of(), wrong);
    }
}
