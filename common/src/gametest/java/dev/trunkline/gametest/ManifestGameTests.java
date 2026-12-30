package dev.trunkline.gametest;

import static dev.trunkline.gametest.GameTests.EMPTY_STRUCTURE;

import dan200.computercraft.api.pocket.IPocketUpgrade;
import dan200.computercraft.api.turtle.ITurtleUpgrade;
import dev.trunkline.api.Connection;
import dev.trunkline.api.Datagram;
import dev.trunkline.api.DeviceStatus;
import dev.trunkline.api.Diagnosis;
import dev.trunkline.api.NetworkNodeBlock;
import dev.trunkline.api.ServiceHost;
import dev.trunkline.api.SocketState;
import dev.trunkline.api.TrunklineApi;
import dev.trunkline.api.TrunklineException;
import dev.trunkline.api.TrunklineNetwork;
import dev.trunkline.mod.Payloads;
import dev.trunkline.platform.PayloadSink;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.Member;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.BiConsumer;
import java.util.stream.Collectors;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestRegistry;
import net.minecraft.gametest.framework.TestFunction;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;

/**
 * What the game really holds, written as sorted text files which the build compares between the loaders
 * ({@code compareManifests}), and held against the lists read from the Fabric mod as it was before the port
 * ({@code trunkline-baseline/*.txt}): ids may be added later, never lost.
 */
public final class ManifestGameTests {
    /** Every type of {@code dev.trunkline.api}; PublicApiSourceTest keeps this list complete. */
    private static final List<Class<?>> API = List.of(Connection.class, Datagram.class, DeviceStatus.class,
            Diagnosis.class, NetworkNodeBlock.class, ServiceHost.class, SocketState.class, TrunklineApi.class,
            TrunklineException.class, TrunklineNetwork.class);

    @GameTest(template = EMPTY_STRUCTURE)
    public void registryIds(GameTestHelper helper) {
        var lines = new TreeSet<String>();
        for (Registry<?> registry : BuiltInRegistries.REGISTRY) {
            var label = label(registry);
            for (ResourceLocation id : registry.keySet()) {
                if (id.getNamespace().equals("trunkline")) lines.add(label + " " + id);
            }
        }
        write("registry", lines);
        keepsBaseline(helper, "registry", lines);
        helper.succeed();
    }

    /** CC's two upgrade type registries are named by what they are, not by an id which CC chooses. */
    private static String label(Registry<?> registry) {
        Object key = registry.key();
        if (key.equals(IPocketUpgrade.typeRegistry())) return "pocket_upgrade_type";
        if (key.equals(ITurtleUpgrade.typeRegistry())) return "turtle_upgrade_type";
        return registry.key().location().toString();
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void payloadIds(GameTestHelper helper) {
        var declared = new ArrayList<String>();
        Payloads.register(new PayloadSink() {
            @Override
            public <T extends CustomPacketPayload> void toClient(CustomPacketPayload.Type<T> type,
                    StreamCodec<? super RegistryFriendlyByteBuf, T> codec) {
                declared.add("toClient " + type.id());
            }

            @Override
            public <T extends CustomPacketPayload> void toServer(CustomPacketPayload.Type<T> type,
                    StreamCodec<? super RegistryFriendlyByteBuf, T> codec, BiConsumer<T, ServerPlayer> handler) {
                declared.add("toServer " + type.id());
            }
        });
        var lines = new TreeSet<>(declared);
        helper.assertTrue(lines.size() == declared.size(), "a payload is declared twice: " + declared);
        write("payloads", lines);
        keepsBaseline(helper, "payloads", lines);
        helper.succeed();
    }

    /** Every annotated method is registered with the game, under the same name on both loaders. */
    @GameTest(template = EMPTY_STRUCTURE)
    public void testNames(GameTestHelper helper) {
        var annotated = new TreeSet<String>();
        var classNames = new TreeSet<String>();
        for (var type : GameTests.CLASSES) {
            var className = type.getSimpleName().toLowerCase(Locale.ROOT);
            classNames.add(className);
            for (var method : type.getDeclaredMethods()) {
                if (method.isAnnotationPresent(GameTest.class)) {
                    annotated.add(className + "." + method.getName().toLowerCase(Locale.ROOT));
                }
            }
        }
        var registered = GameTestRegistry.getAllTestFunctions().stream().map(TestFunction::testName)
                .filter(name -> classNames.contains(name.substring(0, Math.max(0, name.indexOf('.')))))
                .collect(Collectors.toCollection(TreeSet::new));
        helper.assertTrue(!registered.isEmpty(), "no GameTest is registered");
        helper.assertTrue(registered.equals(annotated), "registered and written tests differ: not registered "
                + without(annotated, registered) + ", unknown " + without(registered, annotated));
        write("tests", registered);
        keepsBaseline(helper, "tests", registered);
        helper.succeed();
    }

    /** The public API as compiled, in Mojang names: a development run of either loader uses them. */
    @GameTest(template = EMPTY_STRUCTURE)
    public void publicApi(GameTestHelper helper) {
        var lines = new TreeSet<String>();
        API.forEach(type -> describe(type, lines));
        helper.assertTrue(!lines.isEmpty(), "the public API is empty");
        write("api", lines);
        helper.succeed();
    }

    private static void describe(Class<?> type, Set<String> lines) {
        if (!visible(type.getModifiers())) return;
        var parent = type.getSuperclass();
        lines.add("type " + Modifier.toString(type.getModifiers()) + " " + type.getName()
                + (parent == null ? "" : " extends " + parent.getName())
                + " implements " + Arrays.stream(type.getInterfaces()).map(Class::getName).sorted().toList());
        var members = new ArrayList<Member>();
        members.addAll(Arrays.asList(type.getDeclaredConstructors()));
        members.addAll(Arrays.asList(type.getDeclaredMethods()));
        members.addAll(Arrays.asList(type.getDeclaredFields()));
        for (var member : members) {
            if (member.isSynthetic() || !visible(member.getModifiers())) continue;
            // toString of a member gives modifiers, types and name.
            lines.add(type.getName() + ": " + member);
        }
        for (var nested : type.getDeclaredClasses()) describe(nested, lines);
    }

    private static boolean visible(int modifiers) {
        return Modifier.isPublic(modifiers) || Modifier.isProtected(modifiers);
    }

    private static Set<String> without(Set<String> all, Set<String> taken) {
        var rest = new TreeSet<>(all);
        rest.removeAll(taken);
        return rest;
    }

    private static void keepsBaseline(GameTestHelper helper, String name, Set<String> lines) {
        var expected = new TreeSet<String>();
        try (var in = ManifestGameTests.class.getResourceAsStream("/trunkline-baseline/" + name + ".txt")) {
            helper.assertTrue(in != null, "no baseline for " + name);
            new String(in.readAllBytes(), StandardCharsets.UTF_8).lines()
                    .filter(line -> !line.isBlank() && !line.startsWith("#")).forEach(expected::add);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        helper.assertTrue(!expected.isEmpty(), "empty baseline for " + name);
        var lost = without(expected, lines);
        helper.assertTrue(lost.isEmpty(), name + " lost since before the port: " + lost);
    }

    /** Into the folder the run configuration names (the loader's build/manifest). */
    private static void write(String name, Set<String> lines) {
        var folder = Path.of(System.getProperty("trunkline.manifest.dir", "manifest"));
        try {
            Files.createDirectories(folder);
            Files.write(folder.resolve(name + ".txt"), lines);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
