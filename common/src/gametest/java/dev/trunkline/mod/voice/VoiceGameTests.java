package dev.trunkline.mod.voice;

import static dev.trunkline.gametest.GameTests.EMPTY_STRUCTURE;

import dev.trunkline.mod.voice.svc.VoiceScenario;
import dev.trunkline.platform.Platform;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;

/** Telephone calls on a running server, with or without Simple Voice Chat ({@code -PwithoutVoicechat}). */
public final class VoiceGameTests {
    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 2000)
    public void callsCarryVoiceOnlyWhereTheyShould(GameTestHelper helper) {
        var rig = new CallRig(helper);
        if (Platform.get().isModLoaded("voicechat")) VoiceScenario.run(rig);
        else rig.runWithoutVoiceMod();
    }
}
