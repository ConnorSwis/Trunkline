package dev.trunkline.core.sim;

import static dev.trunkline.core.sim.Sim.at;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.trunkline.core.security.Crypto;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

/** A password hashed elsewhere becomes the device's, and whoever set one stays unlocked. */
class AdoptedPasswordTest {
    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    @Test
    void anAdoptedPasswordUnlocksAndAdoptingItAgainLocksNobody() {
        var sim = new Sim();
        sim.lan(1);
        var salt = Crypto.randomBytes(16);
        var hash = Crypto.passwordHash(bytes("pw"), salt, 10_000);
        sim.engine.adoptDevicePassword(at(0, 0, 0), salt, hash);
        assertTrue(sim.engine.unlockDevice(1, at(0, 0, 0), bytes("pw")));
        sim.engine.adoptDevicePassword(at(0, 0, 0), salt, hash);
        assertTrue(sim.engine.isUnlocked(1, at(0, 0, 0)));
        sim.engine.setDevicePassword(at(0, 0, 0), bytes("other"));
        assertFalse(sim.engine.isUnlocked(1, at(0, 0, 0)));
    }

    @Test
    void whoeverSetThePasswordStaysUnlocked() {
        var sim = new Sim();
        sim.lan(1);
        sim.engine.setDevicePassword(at(0, 0, 0), bytes("pw"));
        assertFalse(sim.engine.isUnlocked(1, at(0, 0, 0)));
        sim.engine.keepUnlocked(1, at(0, 0, 0));
        assertTrue(sim.engine.isUnlocked(1, at(0, 0, 0)));
    }
}
