package dev.trunkline.neoforge.gametest;

import dev.trunkline.demo.DemoCommand;
import dev.trunkline.gametest.ApiTestContent;
import dev.trunkline.gametest.CancelledPlacementGameTests;
import dev.trunkline.gametest.GameTests;
import dev.trunkline.gametest.WrenchGameTests;
import java.io.File;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;
import javax.xml.parsers.ParserConfigurationException;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestGenerator;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestInfo;
import net.minecraft.gametest.framework.GlobalTestReporter;
import net.minecraft.gametest.framework.JUnitLikeTestReporter;
import net.minecraft.gametest.framework.LogTestReporter;
import net.minecraft.gametest.framework.StructureUtils;
import net.minecraft.gametest.framework.TestFunction;
import net.minecraft.network.Connection;
import net.minecraft.network.ConnectionProtocol;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.RegisterGameTestsEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.level.BlockEvent;
import net.neoforged.neoforge.network.registration.ChannelAttributes;
import net.neoforged.neoforge.network.registration.NetworkChannel;
import net.neoforged.neoforge.network.registration.NetworkPayloadSetup;
import net.neoforged.neoforge.network.registration.NetworkRegistry;
import net.neoforged.neoforge.registries.RegisterEvent;

/**
 * NeoForge's entry for the shared GameTests. It is a second entry class of the mod itself: in the GameTest run
 * the test sources are part of the "trunkline" module, because they share packages with it.
 *
 * <p>The shared bodies carry only vanilla's {@code @GameTest}, whose template NeoForge would prefix with a
 * namespace and class name. So the tests are generated here, with names and settings as Fabric gives them.
 */
@Mod("trunkline")
public final class GameTestsNeoForge {
    public GameTestsNeoForge(IEventBus modBus) {
        // ApiTestContent makes its blocks when it is first touched: only in the block registry's event.
        modBus.addListener((RegisterEvent event) -> {
            if (!event.getRegistryKey().equals(Registries.BLOCK)) return;
            ApiTestContent.blocks().forEach((id, block) -> event.register(Registries.BLOCK, id, () -> block));
        });
        modBus.addListener((RegisterGameTestsEvent event) -> {
            report();
            event.register(GameTestsNeoForge.class);
        });
        // /trunkline demo is test-only: DemoGameTests and PlanGameTests type it.
        NeoForge.EVENT_BUS.addListener((RegisterCommandsEvent event) -> DemoCommand.register(event.getDispatcher()));
        // Stands in for a claim mod in the wrench tests.
        NeoForge.EVENT_BUS.addListener((BlockEvent.BreakEvent event) -> {
            if (WrenchGameTests.PROTECTED.contains(event.getPos())) event.setCanceled(true);
        });
        // And for one which refuses a placement after the block is there.
        NeoForge.EVENT_BUS.addListener((BlockEvent.EntityPlaceEvent event) -> {
            if (CancelledPlacementGameTests.REFUSED.contains(event.getPos())) event.setCanceled(true);
        });
        // The tests' players have no client, so nothing was negotiated with them, and NeoForge throws when any mod
        // (CC: Tweaked's computers, a menu with opening data) sends to such a player.
        NeoForge.EVENT_BUS.addListener((PlayerEvent.PlayerLoggedInEvent event) -> {
            if (event.getEntity() instanceof ServerPlayer player) allChannelsButOurs(player.connection.getConnection());
        });
    }

    /**
     * NeoForge's own set-up of a test connection, without Trunkline's payloads: our code then finds, as with
     * Fabric's test players, that this player cannot show our screens.
     */
    private static void allChannelsButOurs(Connection connection) {
        NetworkRegistry.configureMockConnection(connection);
        var channels = new HashMap<ConnectionProtocol, Map<ResourceLocation, NetworkChannel>>();
        ChannelAttributes.getPayloadSetup(connection).channels().forEach((protocol, known) -> channels.put(protocol,
                known.entrySet().stream().filter(channel -> !channel.getKey().getNamespace().equals("trunkline"))
                        .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue))));
        ChannelAttributes.setPayloadSetup(connection, new NetworkPayloadSetup(channels));
    }

    @GameTestGenerator
    public static Collection<TestFunction> sharedTests() {
        var tests = new ArrayList<TestFunction>();
        var classes = new ArrayList<Class<?>>(GameTests.CLASSES);
        // What only NeoForge can do: a placement refused after the block is there.
        classes.add(CancelledPlacementGameTests.class);
        for (var type : classes) {
            var methods = Arrays.stream(type.getDeclaredMethods()).sorted(Comparator.comparing(Method::getName)).toList();
            for (var method : methods) {
                var test = method.getAnnotation(GameTest.class);
                if (test == null) continue;
                var name = type.getSimpleName().toLowerCase(Locale.ROOT) + "."
                        + method.getName().toLowerCase(Locale.ROOT);
                // The same argument order as vanilla's own conversion of the annotation.
                tests.add(new TestFunction(test.batch(), name, test.template(),
                        StructureUtils.getRotationForRotationSteps(test.rotationSteps()), test.timeoutTicks(),
                        test.setupTicks(), test.required(), test.manualOnly(), test.requiredSuccesses(),
                        test.attempts(), test.skyAccess(), helper -> invoke(method, helper)));
            }
        }
        // -PgameTests=name,name keeps the tests whose name contains one of them, as on Fabric.
        var wanted = System.getProperty("trunkline.gametest.only", "").toLowerCase(Locale.ROOT).split(",");
        tests.removeIf(test -> Arrays.stream(wanted).noneMatch(name -> test.testName().contains(name.strip())));
        if (tests.isEmpty()) throw new IllegalStateException("no GameTest found");
        return tests;
    }

    /** A new instance for every run of a test, as on Fabric. */
    private static void invoke(Method method, GameTestHelper helper) {
        try {
            method.invoke(method.getDeclaringClass().getConstructor().newInstance(), helper);
        } catch (InvocationTargetException e) {
            // Assertions are runtime exceptions and must reach the game as they are.
            if (e.getCause() instanceof RuntimeException failure) throw failure;
            throw new RuntimeException(e.getCause());
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("cannot run GameTest " + method, e);
        }
    }

    /** The JUnit report which Fabric writes by a system property of its own; the log lines stay. */
    private static void report() {
        var path = System.getProperty("trunkline.gametest.report");
        if (path == null) return;
        var file = new File(path).getAbsoluteFile();
        file.getParentFile().mkdirs();
        try {
            var log = new LogTestReporter();
            GlobalTestReporter.replaceWith(new JUnitLikeTestReporter(file) {
                @Override
                public void onTestFailed(GameTestInfo info) {
                    log.onTestFailed(info);
                    super.onTestFailed(info);
                }

                @Override
                public void onTestSuccess(GameTestInfo info) {
                    log.onTestSuccess(info);
                    super.onTestSuccess(info);
                }
            });
        } catch (ParserConfigurationException e) {
            throw new IllegalStateException("cannot write the GameTest report", e);
        }
    }
}
