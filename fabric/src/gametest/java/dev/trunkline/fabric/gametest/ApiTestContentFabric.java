package dev.trunkline.fabric.gametest;

import dev.trunkline.demo.DemoCommand;
import dev.trunkline.gametest.ApiTestContent;
import dev.trunkline.gametest.WrenchGameTests;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import java.util.Arrays;
import java.util.Locale;
import net.minecraft.gametest.framework.GameTestRegistry;

/** Fabric's registration of the GameTests' own blocks. The tests themselves are entry points of their own. */
public final class ApiTestContentFabric implements ModInitializer {
    @Override
    public void onInitialize() {
        ApiTestContent.blocks().forEach((id, block) -> Registry.register(BuiltInRegistries.BLOCK, id, block));
        // Stands in for a claim mod in the wrench tests.
        PlayerBlockBreakEvents.BEFORE.register(
                (level, player, pos, state, entity) -> !WrenchGameTests.PROTECTED.contains(pos));
        // /trunkline demo is test-only: DemoGameTests and PlanGameTests type it.
        CommandRegistrationCallback.EVENT.register((dispatcher, access, environment) -> DemoCommand.register(dispatcher));
        onlyAskedFor(System.getProperty("trunkline.gametest.only", ""));
    }

    /**
     * For working on a few tests: {@code -PgameTests=name,name} keeps those whose name (class.method, lower case)
     * contains one of them. Off unless asked for. Fabric has registered the tests by now:
     * the build switches the mod shuffle off for a filtered run, and its mod id sorts first.
     */
    private static void onlyAskedFor(String names) {
        if (names.isBlank()) return;
        var wanted = names.toLowerCase(Locale.ROOT).split(",");
        var tests = GameTestRegistry.getAllTestFunctions();
        tests.removeIf(test -> Arrays.stream(wanted).noneMatch(name -> test.testName().contains(name.strip())));
        if (tests.isEmpty()) throw new IllegalStateException("No GameTest matches " + names);
    }
}
