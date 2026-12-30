package dev.trunkline.testing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.trunkline.luabridge.TrunklineLuaApi;
import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

class HarnessTest {
    @Test
    void severalRealComputersRunTheRomOverlayAndTheTrunklineGlobal() throws IOException, URISyntaxException {
        var selfTestRom = Path.of(HarnessTest.class.getResource("/overlay-selftest").toURI());
        var shipped = shippedRomFiles();
        var expected = shipped.stream().map(file -> "\"rom/" + file + "\",").reduce("", String::concat);

        try (var world = new LuaWorld(selfTestRom)) {
            var nodes = List.of(world.computer(1), world.computer(2), world.computer(3));
            for (var node : nodes) {
                node.addApi(new TrunklineLuaApi()).run("""
                        harness.put("id", os.getComputerID())
                        harness.put("version", trunkline.apiVersion())
                        -- CC's own ROM is still there underneath the overlay.
                        harness.put("craftos", os.version())
                        harness.put("overlay", require("trunkline_selftest.marker"))
                        for _, path in ipairs({ %s }) do
                          assert(fs.exists(path), "missing from ROM: " .. path)
                        end
                        sleep(0.2)
                        """.formatted(expected));
            }
            world.runPrograms(Duration.ofSeconds(20));

            for (var node : nodes) {
                assertEquals((double) node.computer().getID(), node.value("id"));
                assertEquals(1.0, node.value("version"));
                assertEquals("CraftOS 1.9", node.value("craftos"));
                assertEquals("loaded from an overlay", node.value("overlay"));
            }
        }
    }

    @Test
    void aLuaErrorFailsTheTestWithItsMessage() {
        try (var world = new LuaWorld()) {
            world.computer(1).run("error('deliberate failure')");
            var thrown = assertThrows(AssertionError.class, () -> world.runPrograms(Duration.ofSeconds(20)));
            assertTrue(thrown.getMessage().contains("deliberate failure"), thrown.getMessage());
        }
    }

    /** See {@link LuaWorld#close}: it must be quick, and leave no computer and no thread behind. */
    @Test
    void closingAWorldStopsItsComputersAndThreadsAtOnce() throws InterruptedException {
        var before = computerThreads();
        var world = new LuaWorld();
        var sleeping = world.computer(1).run("harness.put('up', true) while true do sleep(1) end");
        var spinning = world.computer(2).run("harness.put('up', true) while true do end");
        sleeping.computer().turnOn();
        world.runUntil(() -> sleeping.value("up") != null, Duration.ofSeconds(20));
        spinning.computer().turnOn();
        world.runUntil(() -> spinning.value("up") != null, Duration.ofSeconds(20));
        var started = computerThreads();
        started.removeAll(before);
        assertFalse(started.isEmpty(), "found none of the computer threads");

        var from = System.nanoTime();
        world.close();
        var took = Duration.ofNanos(System.nanoTime() - from);

        assertTrue(took.compareTo(Duration.ofSeconds(2)) < 0, "close took " + took);
        assertFalse(sleeping.computer().isOn());
        assertFalse(spinning.computer().isOn());
        for (var thread : started) {
            thread.join(1000);
            assertFalse(thread.isAlive(), thread.getName() + " outlived its world");
        }
    }

    private static Set<Thread> computerThreads() {
        return Thread.getAllStackTraces().keySet().stream()
                .filter(thread -> thread.getName().startsWith("ComputerCraft-Computer-"))
                .collect(Collectors.toSet());
    }

    /** Every file the mod ships in its ROM, relative to the ROM root. */
    private static List<String> shippedRomFiles() throws IOException {
        var root = LuaWorld.modRom();
        if (!Files.isDirectory(root)) return List.of();
        try (var files = Files.walk(root)) {
            return files.filter(Files::isRegularFile)
                    .filter(file -> !file.getFileName().toString().startsWith("."))
                    .map(file -> root.relativize(file).toString().replace('\\', '/'))
                    .sorted()
                    .toList();
        }
    }

    /** A computer in the middle of its turn when the world closes is off all the same. */
    @Test
    void aWorldClosesWhileItsComputersRun() {
        for (int i = 0; i < 60; i++) {
            try (var world = new LuaWorld()) {
                var node = world.computer(1).run("while true do os.queueEvent('x') os.pullEvent('x') end");
                node.computer().turnOn();
                for (int tick = 0; tick < 4; tick++) world.step();
            }
        }
    }
}
