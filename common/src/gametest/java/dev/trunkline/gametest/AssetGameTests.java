package dev.trunkline.gametest;

import static dev.trunkline.gametest.GameTests.EMPTY_STRUCTURE;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dan200.computercraft.api.pocket.IPocketUpgrade;
import dan200.computercraft.api.turtle.ITurtleUpgrade;
import dev.trunkline.mod.ModContent;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.Block;

/** Every registered block, item and upgrade has all its files. */
public final class AssetGameTests {
    private static boolean exists(String path) {
        return ModContent.class.getResource(path) != null;
    }

    private static JsonObject read(String path) {
        try (var in = ModContent.class.getResourceAsStream(path)) {
            return JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8)).getAsJsonObject();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static String file(String id, String folder, String suffix) {
        var location = ResourceLocation.parse(id);
        return "/assets/" + location.getNamespace() + "/" + folder + "/" + location.getPath() + suffix;
    }

    private static void model(String id, List<String> problems) {
        var location = ResourceLocation.parse(id);
        if (!location.getNamespace().equals("trunkline")) return;
        var path = file(id, "models", ".json");
        if (!exists(path)) {
            problems.add("missing model " + id);
            return;
        }
        var json = read(path);
        if (json.has("parent")) model(json.get("parent").getAsString(), problems);
        if (!json.has("textures")) return;
        for (var texture : json.getAsJsonObject("textures").entrySet()) {
            var value = texture.getValue().getAsString();
            if (value.startsWith("trunkline:") && !exists(file(value, "textures", ".png"))) {
                problems.add(id + ": missing texture " + value);
            }
        }
    }

    private static List<String> models(JsonElement element) {
        var out = new ArrayList<String>();
        if (element.isJsonArray()) element.getAsJsonArray().forEach(e -> out.addAll(models(e)));
        else if (element.getAsJsonObject().has("apply")) out.addAll(models(element.getAsJsonObject().get("apply")));
        else out.add(element.getAsJsonObject().get("model").getAsString());
        return out;
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void everythingRegisteredHasItsAssetsAndData(GameTestHelper helper) {
        var problems = new ArrayList<String>();
        var lang = read("/assets/trunkline/lang/en_us.json");
        var server = helper.getLevel().getServer();
        for (Item item : BuiltInRegistries.ITEM) {
            var id = BuiltInRegistries.ITEM.getKey(item);
            if (!id.getNamespace().equals("trunkline")) continue;
            if (!lang.has(item.getDescriptionId())) problems.add("no name for " + id);
            model("trunkline:item/" + id.getPath(), problems);
            var recipe = server.getRecipeManager().byKey(id);
            if (recipe.isEmpty() || !recipe.get().value().getResultItem(helper.getLevel().registryAccess()).is(item)) {
                problems.add("no recipe for " + id);
            }
        }
        for (Block block : ModContent.blocks()) {
            var id = BuiltInRegistries.BLOCK.getKey(block);
            var state = "/assets/trunkline/blockstates/" + id.getPath() + ".json";
            if (!exists(state)) {
                problems.add("no block state for " + id);
                continue;
            }
            var json = read(state);
            var variants = json.has("variants") ? json.getAsJsonObject("variants").entrySet().stream()
                    .flatMap(e -> models(e.getValue()).stream()).toList() : models(json.get("multipart"));
            variants.forEach(m -> model(m, problems));
            if (!exists("/data/trunkline/loot_table/blocks/" + id.getPath() + ".json")) {
                problems.add("no loot table for " + id);
            }
        }
        if (!lang.has("itemGroup.trunkline.main")) problems.add("no creative tab name");
        var upgrade = ResourceLocation.fromNamespaceAndPath("trunkline", "wireless_nic");
        var registries = server.registryAccess();
        if (!registries.registryOrThrow(ITurtleUpgrade.REGISTRY).containsKey(upgrade)) problems.add("no turtle upgrade");
        if (!registries.registryOrThrow(IPocketUpgrade.REGISTRY).containsKey(upgrade)) problems.add("no pocket upgrade");
        helper.assertTrue(problems.isEmpty(), String.join("; ", problems));
        helper.succeed();
    }
}
