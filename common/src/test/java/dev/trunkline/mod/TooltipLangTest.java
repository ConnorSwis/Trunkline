package dev.trunkline.mod;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import com.google.gson.JsonParser;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/** Every Trunkline block and item explains itself in its tooltip. */
class TooltipLangTest {
    private static final Pattern NAME = Pattern.compile("(?:block|item)\\.trunkline\\.([a-z_]+)");

    @Test
    void everyBlockAndItemHasATooltip() throws IOException {
        try (var stream = TooltipLangTest.class.getResourceAsStream("/assets/trunkline/lang/en_us.json")) {
            var lang = JsonParser.parseReader(new InputStreamReader(stream, StandardCharsets.UTF_8)).getAsJsonObject();
            var named = 0;
            List<String> missing = new ArrayList<>();
            for (var key : lang.keySet()) {
                var match = NAME.matcher(key);
                if (!match.matches()) continue;
                named++;
                if (!lang.has("tooltip.trunkline." + match.group(1))) missing.add(match.group(1));
            }
            assertFalse(named == 0, "no block or item names found");
            assertEquals(List.of(), missing, "without a tooltip");
        }
    }
}
