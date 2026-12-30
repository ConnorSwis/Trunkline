package dev.trunkline.mod.persist;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import dev.trunkline.core.engine.Stats;
import java.util.List;
import java.util.Locale;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.LevelResource;

/**
 * {@code /trunkline stats [storage|reset|--json]}, operators only.
 *
 * <p>Owner: storage.
 */
public final class StatsCommand {
    /** The disk is walked at most this often; in between the last figures are shown again. */
    static final long WALK_MILLIS = 60_000;

    private static List<StorageWalk.Area> areas;
    private static MinecraftServer walked;
    private static long walkedAt;
    /** The server whose files are being counted, or null. */
    private static MinecraftServer walking;

    private StatsCommand() {
    }

    /** Adds the {@code stats} branch to {@code /trunkline}. */
    public static void register(LiteralArgumentBuilder<CommandSourceStack> root) {
        root.then(Commands.literal("stats").requires(source -> source.hasPermission(2))
                .executes(context -> show(context.getSource()))
                .then(Commands.literal("--json").executes(context -> json(context.getSource())))
                .then(Commands.literal("reset").executes(context -> {
                    Stats.shared().reset();
                    context.getSource().sendSuccess(() -> text("reset", "Counters and timings start again."), true);
                    return 1;
                }))
                .then(Commands.literal("storage").executes(context -> storage(context.getSource(), false))
                        .then(Commands.literal("--json").executes(context -> storage(context.getSource(), true)))));
    }

    private static Component text(String key, String fallback, Object... args) {
        return Component.translatableWithFallback("commands.trunkline.stats." + key, fallback, args);
    }

    private static void line(CommandSourceStack source, Component line) {
        source.sendSuccess(() -> line, false);
    }

    private static int show(CommandSourceStack source) {
        var snapshot = Stats.shared().snapshot();
        line(source, text("title", "Trunkline figures of the last %s s", snapshot.periodMillis() / 1000));
        for (var timing : snapshot.timings()) {
            line(source, text("timing", "%s: %s runs, average %s ms, 99%% %s ms, worst %s ms", timing.part(),
                    timing.count(), millis(timing.avgNanos()), millis(timing.p99Nanos()), millis(timing.maxNanos())));
        }
        for (var section : snapshot.sections()) {
            line(source, text("section", "[%s]", section.name()));
            for (var gauge : section.gauges()) {
                line(source, gauge.capacity() > 0
                        ? text("gauge_of", " %s: %s of %s %s", gauge.id(), gauge.value(), gauge.capacity(),
                                gauge.unit())
                        : text("gauge", " %s: %s %s", gauge.id(), gauge.value(), gauge.unit()));
            }
        }
        long[] payloads = new long[2];
        snapshot.counters().forEach((name, value) -> {
            if (!name.endsWith(".bytes")) return;
            if (name.startsWith("s2c.")) payloads[0] += value;
            else if (name.startsWith("c2s.")) payloads[1] += value;
        });
        line(source, text("bytes", "Payload bytes before compression: %s to players, %s from players",
                payloads[0], payloads[1]));
        line(source, text("more", "All counters: /trunkline stats --json. Disk use: /trunkline stats storage"));
        return 1;
    }

    private static String millis(long nanos) {
        return String.format(Locale.ROOT, "%.2f", nanos / 1_000_000.0);
    }

    /** One object: {@code periodMillis}, {@code counters}, {@code timings} and {@code gauges}, all by stable key. */
    static JsonObject json(Stats.Snapshot snapshot) {
        var out = new JsonObject();
        out.addProperty("periodMillis", snapshot.periodMillis());
        var counters = new JsonObject();
        snapshot.counters().forEach(counters::addProperty);
        out.add("counters", counters);
        var timings = new JsonObject();
        for (var timing : snapshot.timings()) {
            var one = new JsonObject();
            one.addProperty("count", timing.count());
            one.addProperty("avgNanos", timing.avgNanos());
            one.addProperty("p99Nanos", timing.p99Nanos());
            one.addProperty("maxNanos", timing.maxNanos());
            timings.add(timing.part(), one);
        }
        out.add("timings", timings);
        var gauges = new JsonObject();
        for (var section : snapshot.sections()) {
            for (var gauge : section.gauges()) {
                var one = new JsonObject();
                one.addProperty("section", section.name());
                one.addProperty("value", gauge.value());
                one.addProperty("capacity", gauge.capacity());
                one.addProperty("unit", gauge.unit());
                gauges.add(gauge.id(), one);
            }
        }
        out.add("gauges", gauges);
        return out;
    }

    private static int json(CommandSourceStack source) {
        var out = json(Stats.shared().snapshot()).toString();
        line(source, Component.literal(out));
        return 1;
    }

    private static int storage(CommandSourceStack source, boolean asJson) {
        var server = source.getServer();
        long now = System.currentTimeMillis();
        if (walked == server && areas != null && now - walkedAt < WALK_MILLIS) {
            report(source, areas, asJson);
            return 1;
        }
        if (walking == server) {
            line(source, text("walking", "The disk is being counted already."));
            return 0;
        }
        walking = server;
        var world = server.getWorldPath(LevelResource.ROOT);
        line(source, text("counting", "Counting the files; the answer follows."));
        var thread = new Thread(() -> {
            List<StorageWalk.Area> found = List.of();
            try {
                found = StorageWalk.walk(StorageWalk.folders(world), StorageWalk.MAX_FILES);
            } finally {
                var result = found;
                server.execute(() -> {
                    if (walking == server) walking = null;
                    walked = server;
                    walkedAt = System.currentTimeMillis();
                    areas = result;
                    report(source, result, asJson);
                });
            }
        }, "trunkline-storage-walk");
        thread.setDaemon(true);
        thread.setPriority(Thread.MIN_PRIORITY);
        thread.start();
        return 1;
    }

    private static void report(CommandSourceStack source, List<StorageWalk.Area> found, boolean asJson) {
        if (asJson) {
            var array = new JsonArray();
            for (var area : found) {
                var one = new JsonObject();
                one.addProperty("name", area.name());
                one.addProperty("files", area.files());
                one.addProperty("bytes", area.bytes());
                one.addProperty("allocatedEstimate", area.allocated());
                one.addProperty("partial", area.partial());
                array.add(one);
            }
            line(source, Component.literal(array.toString()));
            return;
        }
        for (var area : found) {
            line(source, text("area", "%s: %s files, %s KiB, about %s KiB on disk", area.name(), area.files(),
                    area.bytes() / 1024, area.allocated() / 1024));
            if (area.partial()) line(source, text("partial", " Not everything was counted."));
        }
    }
}
