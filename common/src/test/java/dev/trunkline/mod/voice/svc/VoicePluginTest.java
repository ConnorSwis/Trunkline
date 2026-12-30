package dev.trunkline.mod.voice.svc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonParser;
import de.maxhenkel.voicechat.api.events.MicrophonePacketEvent;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import org.junit.jupiter.api.Test;

class VoicePluginTest {
    @Test
    void microphonePacketsAreHandledAfterModerationPlugins() {
        var priorities = new HashMap<Class<?>, Integer>();
        new VoicePlugin().registerEvents(new de.maxhenkel.voicechat.api.events.EventRegistration() {
            @Override
            public <T extends de.maxhenkel.voicechat.api.events.Event> void registerEvent(Class<T> type,
                    java.util.function.Consumer<T> handler, int priority) {
                priorities.put(type, priority);
            }
        });
        assertEquals(3, priorities.size());
        // Higher runs first, and a cancelled event reaches nobody after that.
        assertTrue(priorities.get(MicrophonePacketEvent.class) < 0);
    }

    @Test
    void volumeCategoriesAreValidAndTranslated() throws IOException {
        var lang = JsonParser.parseString(Files.readString(
                Path.of("src/main/resources/assets/trunkline/lang/en_us.json"))).getAsJsonObject();
        for (var id : new String[] { SvcRelay.CATEGORY, SvcRelay.SPEAKER_CATEGORY }) {
            assertTrue(id.matches("^[a-z_]{1,16}$"), id); // the voice mod's rule
            assertTrue(lang.has("category.trunkline." + id), id);
            assertTrue(lang.has("category.trunkline." + id + ".description"), id);
        }
    }
}
