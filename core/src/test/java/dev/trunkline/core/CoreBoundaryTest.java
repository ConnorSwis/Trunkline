package dev.trunkline.core;

import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class CoreBoundaryTest {
    @Test
    void coreCannotSeeMinecraftFabricOrComputerCraft() {
        for (var name : new String[] {
                "net.minecraft.core.BlockPos",
                "net.fabricmc.api.ModInitializer",
                "dan200.computercraft.api.lua.ILuaAPI" }) {
            assertThrows(ClassNotFoundException.class, () -> Class.forName(name), name);
        }
    }
}
