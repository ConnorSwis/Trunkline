package dev.trunkline.shots.mixin;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Development tool of scripts/perf/run_client.py, never shipped. With {@code -Dtrunkline.frames=FILE} every
 * frame's time (nanoseconds since the one before) is appended to FILE with the wall clock in milliseconds. One
 * line per frame, flushed once a second; nothing without the property. Links no Trunkline class, so the same file
 * is put into the baseline's client harness.
 */
@Mixin(Minecraft.class)
public class FrameTimeMixin {
    @Unique
    private static BufferedWriter trunkline$frames;
    @Unique
    private static long trunkline$last;
    @Unique
    private static long trunkline$flushed;
    @Unique
    private static boolean trunkline$off;

    @Inject(method = "runTick", at = @At("HEAD"))
    private void trunkline$frame(boolean render, CallbackInfo info) {
        if (trunkline$off || !render) return;
        long now = System.nanoTime();
        try {
            if (trunkline$frames == null) {
                var target = System.getProperty("trunkline.frames");
                if (target == null) {
                    trunkline$off = true;
                    return;
                }
                trunkline$frames = Files.newBufferedWriter(Path.of(target));
            } else {
                trunkline$frames.write(System.currentTimeMillis() + "," + (now - trunkline$last) + "\n");
                if (now - trunkline$flushed > 1_000_000_000L) {
                    trunkline$frames.flush();
                    trunkline$flushed = now;
                }
            }
            trunkline$last = now;
        } catch (IOException e) {
            trunkline$off = true;
        }
    }
}
