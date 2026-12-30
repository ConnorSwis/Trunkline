package dev.trunkline.mod;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * The order in which the shared parts are called, and that each loader calls each entry once. Read from the
 * sources, since the calls need a running server.
 */
class LifecycleOrderTest {
    private static final String SHARED = "src/main/java/dev/trunkline/mod/Lifecycle.java";
    // Spelt in parts: the build refuses a compiled class of common/ which holds a loader's package name.
    private static final Path FABRIC = Path.of("..", "fabric", "src", "main", "java", "dev", "trunkline", "fabric");
    private static final Path NEOFORGE =
            Path.of("..", "neoforge", "src", "main", "java", "dev", "trunkline", "neoforge");

    @Test
    void setupLoadsTheConfigThenRegistersTheSessionApiBeforeTheGlobal() throws IOException {
        assertOrder("setup", "TrunklineConfig.load", "registerAPIFactory(ComputerApis::session)",
                "registerAPIFactory(ComputerApis::global)");
    }

    @Test
    void partsAreCalledInTheOrderOfBeforeThePort() throws IOException {
        assertOrder("serverStarted", "PhoneScreens.serverStarted");
        assertOrder("overworldLoaded", "WorldStore.start", "NetworkService.start");
        assertOrder("chunkLoaded", "service.chunkLoaded");
        assertOrder("serverTick", "ServicePackets.serverTick", "PhoneScreens.serverTick", "FaxScreens.serverTick",
                "networkTick", "CellMod.serverTick", "VoiceMod.serverTick", "WorldStore.serverTick");
        assertOrder("playerLeft", "ScreenPackets.playerLeft", "ServicePackets.playerLeft", "PhonePackets.playerLeft",
                "VoiceMod.playerLost");
        assertOrder("playerDied", "VoiceMod.playerLost");
        assertOrder("playerChangedWorld", "VoiceMod.playerChangedWorld");
        assertOrder("serverStopped", "PhoneScreens.serverStopped", "FaxScreens.serverStopped",
                "LockerScreens.serverStopped", "CellMod.serverStopped", "NetworkService.stop", "VoiceMod.serverStopped", "Sims.stop",
                "WebApps.stop", "SignedCheck.stop", "WorldStore.stop");
        assertOrder("commands", "TrunklineCommands.register");
    }

    @Test
    void bothLoadersCallEveryEntryExactlyOnce() throws IOException {
        var entries = new ArrayList<String>();
        var matcher = Pattern.compile("public static void (\\w+)\\(").matcher(Files.readString(Path.of(SHARED)));
        while (matcher.find()) entries.add(matcher.group(1));
        assertEquals(10, entries.size(), entries.toString());
        assertCallsOnce(entries, FABRIC.resolve("TrunklineFabric.java"), FABRIC.resolve("FabricEvents.java"));
        assertCallsOnce(entries, NEOFORGE.resolve("TrunklineNeoForge.java"), NEOFORGE.resolve("NeoForgeEvents.java"));
    }

    private static void assertCallsOnce(List<String> entries, Path... files) throws IOException {
        var text = new StringBuilder();
        for (var file : files) text.append(Files.readString(file));
        for (var entry : entries) {
            var calls = Pattern.compile("Lifecycle(\\.|::)" + entry + "\\b").matcher(text).results().count();
            assertEquals(1, calls, files[0] + " and its events: " + entry);
        }
    }

    /** The body of the method holds these calls, each once, in this order. */
    private static void assertOrder(String method, String... calls) throws IOException {
        var source = Files.readString(Path.of(SHARED));
        int start = source.indexOf("public static void " + method + "(");
        assertTrue(start >= 0, method);
        int end = source.indexOf("\n    }\n", start);
        var body = source.substring(source.indexOf('{', start), end);
        int last = -1;
        for (var call : calls) {
            int at = body.indexOf(call);
            assertTrue(at > last, method + ": " + call + " is missing or out of order");
            assertEquals(at, body.lastIndexOf(call), method + ": " + call + " twice");
            last = at;
        }
        // Nothing else from the mod's parts is called here.
        var parts = Pattern.compile("\\b\\w+(Screens|Packets|Mod|Service|Commands)\\.(?!current\\b)\\w+\\(")
                .matcher(body).results().count();
        var expected = List.of(calls).stream().filter(c -> c.matches("\\w+(Screens|Packets|Mod|Service|Commands)\\..*"))
                .count();
        assertEquals(expected, parts, method);
    }
}
