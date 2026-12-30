package dev.trunkline.mod;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/** The recipe grids in docs/GAMEPLAY.md are those of the game. */
class DocsRecipeTest {
    private static final Path RECIPES = Path.of("src/main/resources/data/trunkline/recipe");

    /** Whether two grids are the same but for the letters which stand for the ingredients. */
    private static boolean same(String documented, String actual) {
        if (documented.length() != actual.length()) return false;
        var names = new HashMap<Character, Character>();
        var taken = new HashSet<Character>();
        for (int i = 0; i < documented.length(); i++) {
            char a = documented.charAt(i), b = actual.charAt(i);
            if (a == '.' || a == '/' || b == '.' || b == '/') {
                if (a != b) return false;
            } else if (!names.containsKey(a)) {
                if (!taken.add(b)) return false;
                names.put(a, b);
            } else if (names.get(a) != b) {
                return false;
            }
        }
        return true;
    }

    private static String grid(JsonObject recipe) {
        var rows = new ArrayList<String>();
        recipe.getAsJsonArray("pattern").forEach(row -> rows.add(row.getAsString().replace(' ', '.')));
        return String.join("/", rows).replaceAll("\\.+(?=/|$)", "");
    }

    @Test
    void everyShapedRecipeIsInTheTable() throws IOException {
        var text = Files.readString(Path.of("../docs/GAMEPLAY.md"));
        var documented = new ArrayList<String>();
        var row = Pattern.compile("(?m)^\\| [^|]+ \\| `([A-Z./]+)` \\|").matcher(text);
        while (row.find()) documented.add(row.group(1).replaceAll("\\.+(?=/|$)", ""));
        var missing = new ArrayList<String>();
        int shaped = 0;
        try (var files = Files.list(RECIPES)) {
            for (var file : files.sorted().toList()) {
                var recipe = JsonParser.parseString(Files.readString(file)).getAsJsonObject();
                if (!recipe.has("pattern")) continue;
                shaped++;
                var actual = grid(recipe);
                var match = documented.stream().filter(d -> same(d, actual)).findFirst();
                if (match.isPresent()) documented.remove(match.get());
                else missing.add(file.getFileName() + " " + actual);
            }
        }
        assertTrue(shaped > 20, "recipes found: " + shaped);
        assertEquals(List.of(), missing, "recipes whose grid docs/GAMEPLAY.md does not show");
        assertEquals(List.of(), documented, "grids in docs/GAMEPLAY.md which no recipe has");
    }
}
