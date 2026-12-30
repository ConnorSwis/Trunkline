package dev.trunkline.testing;

import dan200.computercraft.api.filesystem.Mount;
import dan200.computercraft.api.filesystem.WritableMount;
import dan200.computercraft.core.ComputerContext;
import dan200.computercraft.core.computer.Computer;
import dan200.computercraft.core.computer.mainthread.MainThread;
import dan200.computercraft.core.computer.mainthread.MainThreadConfig;
import dan200.computercraft.core.filesystem.FileMount;
import dan200.computercraft.core.filesystem.MemoryMount;
import dan200.computercraft.core.terminal.Terminal;
import dan200.computercraft.test.core.computer.BasicEnvironment;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.LongConsumer;

/**
 * A set of real CC: Tweaked computers sharing one JVM, ticked 20 times a second by the test thread.
 *
 * <p>Every computer sees CC's real BIOS and ROM with the mod's ROM layered on top. Java services (such as a
 * network engine) are attached per computer with {@link LuaNode#addApi} and driven with {@link #onTick}.
 */
public final class LuaWorld implements AutoCloseable {
    private static final long TICK_MILLIS = 50;
    private static final long CLOSE_POLL_MILLIS = 5;
    private static final Duration CLOSE_TURNS = Duration.ofSeconds(1);
    private static final Duration CLOSE_TIMEOUT = Duration.ofSeconds(5);

    private final MainThread mainThread = new MainThread(new MainThreadConfig.Basic(Integer.MAX_VALUE, Integer.MAX_VALUE));
    private final List<LuaNode> nodes = new ArrayList<>();
    /** Every computer ever added, also the unloaded ones: {@link #close} checks that all are off. */
    private final List<Computer> computers = new ArrayList<>();
    private final List<LongConsumer> tickHooks = new ArrayList<>();
    private final Mount rom;
    private final ComputerContext context;
    private long tick;
    private long spoke = System.nanoTime();

    /** @param extraRoms test-only ROM directories layered above the mod's ROM. */
    public LuaWorld(Path... extraRoms) {
        var mounted = overlay(overlay(new BasicEnvironment().getRomMount(), bridgeRom()), modRom());
        for (var extra : extraRoms) {
            if (!Files.isDirectory(extra)) throw new IllegalArgumentException("No ROM directory at " + extra);
            mounted = overlay(mounted, extra);
        }
        rom = mounted;
        context = ComputerContext.builder(new Environment(new MemoryMount()))
                .computerThreads(2)
                .mainThreadScheduler(mainThread)
                .disableHttp()
                .build();
    }

    /** The mod's ROM directory, as configured by the Gradle test task. */
    public static Path modRom() {
        var configured = System.getProperty("trunkline.rom");
        if (configured == null) throw new IllegalStateException("System property trunkline.rom is not set (run with Gradle)");
        return Path.of(configured);
    }

    /** examples/ laid out as ROM (see build.gradle), for the tests of what the examples do. */
    public static Path exampleRom() {
        var configured = System.getProperty("trunkline.exampleRom");
        if (configured == null) throw new IllegalStateException("System property trunkline.exampleRom is not set (run with Gradle)");
        return Path.of(configured);
    }

    /** The ROM shipped by the Lua bridge. */
    public static Path bridgeRom() {
        var configured = System.getProperty("trunkline.bridgeRom");
        if (configured == null) throw new IllegalStateException("System property trunkline.bridgeRom is not set (run with Gradle)");
        return Path.of(configured);
    }

    private static Mount overlay(Mount base, Path directory) {
        // A directory which does not exist has nothing to contribute.
        return Files.isDirectory(directory) ? new OverlayMount(new FileMount(directory), base) : base;
    }

    private final class Environment extends BasicEnvironment {
        Environment(WritableMount disk) {
            super(disk);
        }

        @Override
        public Mount getRomMount() {
            return rom;
        }
    }

    /** Adds a computer, not yet turned on, with an empty disk. */
    public LuaNode computer(int id) {
        return computer(id, new MemoryMount());
    }

    /** Adds a computer, not yet turned on, using an existing disk (for example to simulate a reboot). */
    public LuaNode computer(int id, WritableMount disk) {
        var node = new LuaNode(context, new Environment(disk), disk, id);
        nodes.add(node);
        computers.add(node.computer());
        return node;
    }

    /** As {@link #computer(int)}, with a screen of its own size; {@code colour} false is a basic computer. */
    public LuaNode computer(int id, int width, int height, boolean colour) {
        var disk = new MemoryMount();
        var node = new LuaNode(context, new Environment(disk), disk, id, new Terminal(width, height, colour));
        nodes.add(node);
        computers.add(node.computer());
        return node;
    }

    /** Unloads a computer, as a chunk unload would, and stops ticking it. Its disk survives. */
    public void unload(LuaNode node) {
        if (nodes.remove(node)) node.computer().unload();
    }

    /** Runs {@code hook} with the tick number once per tick, after the computers have been ticked. */
    public void onTick(LongConsumer hook) {
        tickHooks.add(hook);
    }

    /** Turns on every computer and ticks until each program run with {@link LuaNode#run} has finished. */
    public void runPrograms(Duration timeout) {
        nodes.forEach(node -> node.computer().turnOn());
        runUntil(() -> nodes.stream().allMatch(node -> !node.hasProgram() || node.isDone()), timeout);
    }

    /** Ticks the world until {@code done} is true. Fails on a Lua program error or on timeout. */
    public void runUntil(BooleanSupplier done, Duration timeout) {
        var deadline = System.nanoTime() + timeout.toNanos();
        while (true) {
            for (var node : nodes) {
                if (node.failure() != null) {
                    throw new AssertionError("Computer " + node.computer().getID() + " failed: " + node.failure() + "\n" + dump());
                }
            }
            if (done.getAsBoolean()) return;
            if (System.nanoTime() > deadline) throw new AssertionError("Timed out after " + timeout + "\n" + dump());
            step();
        }
    }

    /** Runs one tick, then sleeps one tick of real time so computer threads can run. */
    public void step() {
        for (var node : nodes) node.computer().tick();
        mainThread.tick();
        for (var hook : tickHooks) hook.accept(tick);
        tick++;
        // Some tests take minutes; say that the world still ticks, so that a quiet log means it is stuck.
        if (System.nanoTime() - spoke > Duration.ofSeconds(30).toNanos()) {
            spoke = System.nanoTime();
            System.out.println("lua case: still ticking, tick " + tick);
        }
        try {
            Thread.sleep(TICK_MILLIS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while ticking", e);
        }
    }

    private String dump() {
        var out = new StringBuilder();
        for (var node : nodes) {
            out.append("--- computer ").append(node.computer().getID())
                    .append(" on=").append(node.computer().isOn())
                    .append(" values=").append(node.values()).append('\n')
                    .append(node.screen());
        }
        return out.toString();
    }

    /**
     * Unloads every computer and stops the context's threads; fails if a computer is left running.
     *
     * <p>In CC: Tweaked 1.122.0, {@code ComputerThread.stop} waits on a condition which nothing signals, so one
     * call with a long timeout ({@code ensureClosed}) sleeps all of it although the workers have long gone. A
     * short call looks at the number of workers again: it returns true only once every worker has finished, and
     * a worker finishes only when no computer is left in the queue. Calling it again is safe.
     */
    @Override
    public void close() {
        nodes.forEach(node -> node.computer().unload());
        nodes.clear();
        var deadline = System.nanoTime() + CLOSE_TIMEOUT.toNanos();
        try {
            // A computer which is running when it is unloaded shuts down in its next turn, and a context which is
            // stopping gives it none: they have to be off before the context is told to stop. One which never ends
            // its turn cannot be waited for; stopping the context is what aborts it.
            var turns = System.nanoTime() + CLOSE_TURNS.toNanos();
            while (computers.stream().anyMatch(Computer::isOn)) {
                if (System.nanoTime() > turns) break;
                Thread.sleep(1);
            }
            while (!context.close(CLOSE_POLL_MILLIS, TimeUnit.MILLISECONDS)) {
                if (System.nanoTime() > deadline) {
                    throw new IllegalStateException("Failed to shut down the computer context in " + CLOSE_TIMEOUT);
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while closing the computer context", e);
        }
        for (var computer : computers) {
            if (computer.isOn()) throw new IllegalStateException("Computer " + computer.getID() + " still runs after close");
        }
    }

    /** Writes a UTF-8 file to a computer's disk. */
    static void write(WritableMount disk, String path, String contents) {
        try (var channel = disk.openFile(path, java.util.Set.of(java.nio.file.StandardOpenOption.WRITE,
                java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.TRUNCATE_EXISTING))) {
            var buffer = java.nio.ByteBuffer.wrap(contents.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            while (buffer.hasRemaining()) channel.write(buffer);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
