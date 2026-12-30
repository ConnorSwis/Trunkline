package dev.trunkline.shots;

import net.minecraft.client.gui.screens.AccessibilityOnboardingScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.sounds.SoundSource;

/**
 * Development tool, never shipped. Test clients run unattended beside a person at work, so every one of them is
 * silent, whichever test it was started for and whatever its run folder's options said. A run folder which has never
 * been used would open the accessibility questions instead of the title screen, which every script waits for.
 */
public final class Silence {
    void install() {
        Harness.onStarted(client -> {
            client.options.getSoundSourceOptionInstance(SoundSource.MASTER).set(0.0);
            client.options.getSoundSourceOptionInstance(SoundSource.MUSIC).set(0.0);
            client.options.onboardAccessibility = false;
            client.options.save();
        });
        // The questions may already be up by the time the client counts as started.
        Harness.onTick(client -> {
            if (!(client.screen instanceof AccessibilityOnboardingScreen)) return;
            client.options.onboardAccessibility = false;
            client.options.save();
            client.setScreen(new TitleScreen());
        });
    }
}
