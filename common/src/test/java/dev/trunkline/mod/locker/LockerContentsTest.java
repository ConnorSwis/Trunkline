package dev.trunkline.mod.locker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.SharedConstants;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Moving things into a locker's rows: nothing is made or lost. */
class LockerContentsTest {
    @BeforeAll
    static void openRegistries() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    private static RegistryAccess registries() {
        return RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY);
    }

    /** Storage which hands out at most {@code most} things at a time, as a filtered or virtual one may. */
    private static SimpleContainer stingy(int most, ItemStack stack) {
        var container = new SimpleContainer(1) {
            @Override
            public ItemStack removeItem(int slot, int amount) {
                return super.removeItem(slot, Math.min(amount, most));
            }
        };
        container.setItem(0, stack);
        return container;
    }

    @Test
    void onlyWhatTheSourceReallyGivesGoesIn() {
        for (int most : new int[] { 0, 3, 64 }) {
            var from = stingy(most, new ItemStack(Items.APPLE, 10));
            var contents = new LockerContents();
            var over = new ArrayList<ItemStack>();
            int moved = contents.pull(1, from, 0, 8, over::add);
            assertEquals(Math.min(most, 8), moved);
            assertEquals(moved, contents.count(1));
            assertEquals(10, moved + from.getItem(0).getCount(), "nothing made or lost");
            assertTrue(over.isEmpty());
        }
    }

}
