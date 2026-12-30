package dev.trunkline.mod;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TrunklineConfigTest {
    @TempDir
    Path dir;

    private TrunklineConfig load(String text) throws IOException {
        var file = dir.resolve("trunkline.json");
        Files.writeString(file, text);
        return TrunklineConfig.load(file);
    }

    @Test
    void aMissingFileIsWrittenWithTheDefaults() throws IOException {
        var file = dir.resolve("new/trunkline.json");
        TrunklineConfig.load(file);
        var written = Files.readString(file);
        for (var key : List.of("limits", "racks", "registry", "maxPerPlayer", "leaseDays", "quotaPerComputer",
                "quotaPerPlayer", "maxInFlightPerHost")) {
            assertTrue(written.contains("\"" + key + "\""), key);
        }
    }

    @Test
    void everySectionIsRead() throws IOException {
        var config = load("""
                {"limits":{"hopsPerTick":100},
                 "racks":{"enabled":false,"maxPerPlayer":-1,"dimensions":["minecraft:overworld"]},
                 "registry":{"tlds":["lan"],"allowNewTlds":false,"leaseDays":0,"quotaPerPlayer":3}}""");
        assertEquals(100, config.limits.hopsPerTick);
        assertEquals(false, config.racks.enabled);
        assertEquals(-1, config.racks.maxPerPlayer);
        assertEquals(List.of("minecraft:overworld"), config.racks.dimensions);
        assertEquals(List.of("lan"), config.registry.tlds);
        assertEquals(0, config.registry.leaseDays);
        assertEquals(3, config.registry.quotaPerPlayer);
    }

    @Test
    void theLeaseIsNinetyDaysUnlessSet() throws IOException {
        assertEquals(90, load("{}").registry.leaseDays);
        assertEquals(90, load("{\"registry\":{\"leaseDays\":-1}}").registry.leaseDays);
    }

    @Test
    void badValuesAndUnknownKeysKeepTheDefaultsOfTheRest() throws IOException {
        var config = load("""
                {"surprise":{"a":1},"limits":{"hopsPerTick":"many","nonsense":4},
                 "racks":{"maxGlobal":-7,"maxPerPlayer":5}}""");
        assertEquals(new TrunklineConfig().limits.hopsPerTick, config.limits.hopsPerTick);
        assertEquals(16, config.racks.maxGlobal);
        assertEquals(5, config.racks.maxPerPlayer);
    }

    @Test
    void aSectionWhichIsNotAnObjectDoesNotResetTheOthers() throws IOException {
        var config = load("{\"racks\":{\"maxPerPlayer\":5},\"limits\":7,\"registry\":{\"quotaPerOwner\":2}}");
        assertEquals(5, config.racks.maxPerPlayer);
        assertEquals(2, config.registry.quotaPerOwner);
    }

    @Test
    void aNewFileIsVersionTwoAndAFileWithoutOneIsVersionOneAndStaysAsItIs() throws IOException {
        var fresh = dir.resolve("v/trunkline.json");
        TrunklineConfig.load(fresh);
        assertEquals(2, TrunklineConfig.load(fresh).version);

        var old = "{\"racks\":{\"maxPerPlayer\":5}}";
        assertEquals(1, load(old).version);
        assertEquals(old, Files.readString(dir.resolve("trunkline.json")));
    }

    @Test
    void theInternetSectionsAreRead() throws IOException {
        var config = load("""
                {"version":2,"storage":{"reserveMB":0},"network":{"backbone":"off","transitMax":0},
                 "stats":{"enabled":false},"fax":{"maxBooks":3},
                 "web":{"homepage":"www.lan","appsEnabled":false},"registry":{"maxDomains":5}}""");
        assertEquals(0, config.storage.reserveMB);
        assertEquals("off", config.network.backbone);
        assertEquals(0, config.network.transitMax);
        assertEquals(false, config.stats.enabled);
        assertEquals(3, config.fax.maxBooks);
        assertEquals("www.lan", config.web.homepage);
        assertEquals(false, config.web.appsEnabled);
        assertEquals(5, config.registry.maxDomains);
    }

    @Test
    void anUnknownBackboneModeKeepsAuto() throws IOException {
        assertEquals("limited", load("{\"network\":{\"backbone\":\"fast\"}}").network.backbone);
        assertEquals("off", load("{\"network\":{\"backbone\":\"off\"}}").network.backbone);
    }
}
